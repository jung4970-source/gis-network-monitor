package xyz.jigproject.geopulse.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import xyz.jigproject.geopulse.domain.MonitorEvent;
import xyz.jigproject.geopulse.domain.NetworkLink;
import xyz.jigproject.geopulse.domain.NetworkNode;
import xyz.jigproject.geopulse.domain.RoutingPath;
import xyz.jigproject.geopulse.repository.NetworkLinkRepository;
import xyz.jigproject.geopulse.repository.NetworkNodeRepository;
import xyz.jigproject.geopulse.repository.RoutingPathRepository;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * Producer-Consumer asynchronous Traceroute diagnostic queue (LinkedBlockingQueue + Consumer worker).
 * Traces hop-by-hop across routers/facilities from source to destination and pinpoints the exact
 * node/hop where connectivity drops.
 */
@Service
public class DiagnosticQueueService {

    private static final Logger log = LoggerFactory.getLogger(DiagnosticQueueService.class);

    public static class TraceTask {
        public final String jobId;
        public final Long fromNodeId;
        public final Long toNodeId;
        public final Long routingPathId;
        public final boolean simulateBreak;
        public final LocalDateTime queuedAt;

        public TraceTask(String jobId, Long fromNodeId, Long toNodeId, Long routingPathId, boolean simulateBreak) {
            this.jobId = jobId;
            this.fromNodeId = fromNodeId;
            this.toNodeId = toNodeId;
            this.routingPathId = routingPathId;
            this.simulateBreak = simulateBreak;
            this.queuedAt = LocalDateTime.now();
        }
    }

    private final BlockingQueue<TraceTask> queue = new LinkedBlockingQueue<>();
    private final NetworkNodeRepository nodeRepo;
    private final NetworkLinkRepository linkRepo;
    private final RoutingPathRepository routingRepo;
    private final NetworkService networkService;
    private volatile boolean running = true;
    private Thread workerThread;

    public DiagnosticQueueService(
            NetworkNodeRepository nodeRepo,
            NetworkLinkRepository linkRepo,
            RoutingPathRepository routingRepo,
            NetworkService networkService
    ) {
        this.nodeRepo = nodeRepo;
        this.linkRepo = linkRepo;
        this.routingRepo = routingRepo;
        this.networkService = networkService;
    }

    @PostConstruct
    public void startWorker() {
        workerThread = new Thread(this::consumeLoop, "geopulse-traceroute-worker");
        workerThread.setDaemon(true);
        workerThread.start();
        log.info("Asynchronous Traceroute Consumer Worker started.");
    }

    @PreDestroy
    public void stopWorker() {
        running = false;
        if (workerThread != null) workerThread.interrupt();
    }

    public Map<String, Object> enqueueTrace(Long fromNodeId, Long toNodeId, Long routingPathId, boolean simulateBreak) {
        Long srcId = fromNodeId;
        Long dstId = toNodeId;
        String label;

        if (routingPathId != null) {
            RoutingPath rp = routingRepo.findById(routingPathId)
                    .orElseThrow(() -> new IllegalArgumentException("라우팅 경로를 찾을 수 없습니다."));
            srcId = rp.getSourceNodeId();
            dstId = rp.getTargetNodeId();
            label = rp.getName();
        } else {
            if (srcId == null || dstId == null || Objects.equals(srcId, dstId)) {
                throw new IllegalArgumentException("서로 다른 출발·도착 시설물을 선택해 주세요.");
            }
            NetworkNode src = nodeRepo.findById(srcId).orElseThrow(() -> new IllegalArgumentException("출발 시설물을 찾을 수 없습니다."));
            NetworkNode dst = nodeRepo.findById(dstId).orElseThrow(() -> new IllegalArgumentException("도착 시설물을 찾을 수 없습니다."));
            label = src.getName() + " → " + dst.getName();
        }

        String jobId = "TRC-" + (10000 + ThreadLocalRandom.current().nextInt(90000));
        queue.offer(new TraceTask(jobId, srcId, dstId, routingPathId, simulateBreak));

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jobId", jobId);
        resp.put("label", label);
        resp.put("queueSize", queue.size());
        resp.put("status", "QUEUED");

        networkService.publishStreamUpdate("diagnostic-queued", resp);
        return resp;
    }

    public Map<String, Object> enqueueForLink(Long linkId) {
        NetworkLink link = linkRepo.findById(linkId)
                .orElseThrow(() -> new IllegalArgumentException("회선을 찾을 수 없습니다: " + linkId));
        return enqueueTrace(link.getSourceNodeId(), link.getTargetNodeId(), null, false);
    }

    public int getQueueSize() {
        return queue.size();
    }

    private void consumeLoop() {
        while (running) {
            try {
                TraceTask task = queue.take();
                processTrace(task);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception ex) {
                log.error("Traceroute worker error: {}", ex.getMessage());
            }
        }
    }

    private void processTrace(TraceTask task) throws InterruptedException {
        Thread.sleep(1100);

        Map<Long, NetworkNode> nodeMap = nodeRepo.findAll().stream()
                .collect(Collectors.toMap(NetworkNode::getId, n -> n));
        List<NetworkLink> allLinks = linkRepo.findAll();

        List<Long> hopNodeIds = resolveHopNodeIds(task, allLinks);
        if (hopNodeIds.size() < 2) return;

        // Determine if there is an actual DOWN hop along the route
        int realBreakIdx = -1;
        for (int i = 0; i < hopNodeIds.size(); i++) {
            NetworkNode curr = nodeMap.get(hopNodeIds.get(i));
            if (curr == null || "DOWN".equals(curr.getStatus())) {
                realBreakIdx = i;
                break;
            }
            if (i > 0) {
                NetworkLink seg = findLinkBetween(allLinks, hopNodeIds.get(i - 1), hopNodeIds.get(i));
                if (seg != null && "DOWN".equals(seg.getStatus())) {
                    realBreakIdx = i;
                    break;
                }
            }
        }

        // If user enabled simulated break and route is currently all healthy, pick a mid-route hop to demonstrate disconnect
        int breakIdx = realBreakIdx;
        boolean simulated = false;
        if (breakIdx < 0 && task.simulateBreak && hopNodeIds.size() >= 3) {
            breakIdx = ThreadLocalRandom.current().nextInt(1, hopNodeIds.size() - 1);
            simulated = true;
        } else if (breakIdx < 0 && task.simulateBreak && hopNodeIds.size() == 2) {
            breakIdx = 1;
            simulated = true;
        }

        List<Map<String, Object>> hops = new ArrayList<>();
        double cumulativeKm = 0.0;
        int cumulativeRtt = 0;
        NetworkNode disconnectedNode = null;
        int disconnectedHopNum = -1;

        for (int i = 0; i < hopNodeIds.size(); i++) {
            NetworkNode node = nodeMap.get(hopNodeIds.get(i));
            if (node == null) continue;
            NetworkLink segLink = (i > 0) ? findLinkBetween(allLinks, hopNodeIds.get(i - 1), hopNodeIds.get(i)) : null;
            double segKm = (segLink != null && segLink.getDistanceKm() != null) ? segLink.getDistanceKm() : 0.0;
            cumulativeKm = Math.round((cumulativeKm + segKm) * 100.0) / 100.0;

            String hopStatus;
            Integer hopRtt;
            String note;

            if (breakIdx >= 0 && i == breakIdx) {
                hopStatus = "DISCONNECTED";
                hopRtt = null;
                disconnectedNode = node;
                disconnectedHopNum = i + 1;
                note = simulated
                        ? "가상 단절 시뮬레이션 — 이 라우터 홉에서 패킷 타임아웃(* * *)"
                        : "응답 타임아웃(* * *) — 실제 장애/단절 지점 감지";
            } else if (breakIdx >= 0 && i > breakIdx) {
                hopStatus = "UNREACHABLE";
                hopRtt = null;
                note = "이전 홉 단절로 도달 불가";
            } else if ("WARNING".equals(node.getStatus())) {
                hopStatus = "SLOW";
                cumulativeRtt += Math.max(25, node.getLatencyMs() != null ? node.getLatencyMs() : 90);
                hopRtt = cumulativeRtt;
                note = String.format("응답 지연 감지 (CPU %d%%)", node.getCpuUsage());
            } else {
                hopStatus = "OK";
                cumulativeRtt += (i == 0 ? 2 : Math.max(3, (node.getLatencyMs() != null ? node.getLatencyMs() : 8) / 2 + 2));
                hopRtt = cumulativeRtt;
                note = (i == 0) ? "출발 라우터" : (i == hopNodeIds.size() - 1 ? "최종 목적지 도달" : "정상 경유");
            }

            Map<String, Object> h = new LinkedHashMap<>();
            h.put("hopNumber", i + 1);
            h.put("nodeId", node.getId());
            h.put("code", node.getCode());
            h.put("name", node.getName());
            h.put("region", node.getRegion());
            h.put("ipAddress", node.getIpAddress());
            h.put("lng", node.getLongitude());
            h.put("lat", node.getLatitude());
            h.put("linkId", segLink != null ? segLink.getId() : null);
            h.put("linkName", segLink != null ? segLink.getName() : null);
            h.put("segmentKm", segKm);
            h.put("cumulativeKm", cumulativeKm);
            h.put("rttMs", hopRtt);
            h.put("status", hopStatus);
            h.put("note", note);
            hops.add(h);
        }

        NetworkNode srcNode = nodeMap.get(hopNodeIds.get(0));
        NetworkNode dstNode = nodeMap.get(hopNodeIds.get(hopNodeIds.size() - 1));
        boolean reachable = (breakIdx < 0);

        String summary;
        if (reachable) {
            summary = String.format("[%s → %s] Traceroute 완료 — %d홉 전 구간 정상 도달 (총 %.1f km · RTT %dms)",
                    srcNode.getName(), dstNode.getName(), hops.size(), cumulativeKm, cumulativeRtt);
        } else {
            summary = String.format("[%s → %s] Traceroute 단절 감지 — Hop %d [%s (%s)] 지점에서 응답 끊김",
                    srcNode.getName(), dstNode.getName(), disconnectedHopNum,
                    disconnectedNode.getName(), disconnectedNode.getIpAddress());
        }

        MonitorEvent savedEvent = networkService.recordEvent(
                "DIAGNOSTIC",
                reachable ? "INFO" : "CRITICAL",
                disconnectedNode != null ? disconnectedNode : dstNode,
                null,
                summary,
                String.format("Job %s · 총 %d홉 추적 (%s)", task.jobId, hops.size(), reachable ? "정상 도달" : "Hop " + disconnectedHopNum + " 단절"),
                disconnectedNode != null ? disconnectedNode.getLongitude() : dstNode.getLongitude(),
                disconnectedNode != null ? disconnectedNode.getLatitude() : dstNode.getLatitude()
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("jobId", task.jobId);
        result.put("fromNodeId", srcNode.getId());
        result.put("fromName", srcNode.getName());
        result.put("toNodeId", dstNode.getId());
        result.put("toName", dstNode.getName());
        result.put("reachable", reachable);
        result.put("simulated", simulated);
        result.put("disconnectedHopNumber", disconnectedHopNum);
        result.put("disconnectedNodeId", disconnectedNode != null ? disconnectedNode.getId() : null);
        result.put("disconnectedNodeName", disconnectedNode != null ? disconnectedNode.getName() : null);
        result.put("disconnectedLng", disconnectedNode != null ? disconnectedNode.getLongitude() : null);
        result.put("disconnectedLat", disconnectedNode != null ? disconnectedNode.getLatitude() : null);
        result.put("totalDistanceKm", cumulativeKm);
        result.put("totalRttMs", cumulativeRtt);
        result.put("hops", hops);
        result.put("message", summary);
        result.put("remainingQueue", queue.size());
        result.put("event", savedEvent);

        networkService.publishStreamUpdate("diagnostic-result", result);
    }

    private List<Long> resolveHopNodeIds(TraceTask task, List<NetworkLink> allLinks) {
        if (task.routingPathId != null) {
            Optional<RoutingPath> opt = routingRepo.findById(task.routingPathId);
            if (opt.isPresent()) {
                List<Long> parsed = networkService.parseLongList(opt.get().getPrimaryHopIds());
                if (parsed.size() >= 2) return parsed;
            }
        }
        // Try shortest path by hop count (BFS — always finds a connected route across nationwide 38 nodes)
        List<Long> bfs = bfsPath(task.fromNodeId, task.toNodeId, allLinks);
        if (bfs.size() >= 2) return bfs;
        return Arrays.asList(task.fromNodeId, task.toNodeId);
    }

    private List<Long> bfsPath(Long startId, Long endId, List<NetworkLink> allLinks) {
        Map<Long, List<Long>> adj = new HashMap<>();
        for (NetworkLink l : allLinks) {
            adj.computeIfAbsent(l.getSourceNodeId(), k -> new ArrayList<>()).add(l.getTargetNodeId());
            adj.computeIfAbsent(l.getTargetNodeId(), k -> new ArrayList<>()).add(l.getSourceNodeId());
        }
        Queue<List<Long>> q = new ArrayDeque<>();
        Set<Long> visited = new HashSet<>();
        q.offer(Collections.singletonList(startId));
        visited.add(startId);

        while (!q.isEmpty()) {
            List<Long> path = q.poll();
            Long last = path.get(path.size() - 1);
            if (Objects.equals(last, endId)) return path;
            for (Long next : adj.getOrDefault(last, Collections.emptyList())) {
                if (!visited.contains(next)) {
                    visited.add(next);
                    List<Long> nextPath = new ArrayList<>(path);
                    nextPath.add(next);
                    q.offer(nextPath);
                }
            }
        }
        return Collections.emptyList();
    }

    private NetworkLink findLinkBetween(List<NetworkLink> allLinks, Long a, Long b) {
        for (NetworkLink l : allLinks) {
            if ((Objects.equals(l.getSourceNodeId(), a) && Objects.equals(l.getTargetNodeId(), b))
                    || (Objects.equals(l.getSourceNodeId(), b) && Objects.equals(l.getTargetNodeId(), a))) {
                return l;
            }
        }
        return null;
    }
}
