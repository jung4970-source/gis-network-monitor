package xyz.jigproject.geopulse.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.jigproject.geopulse.domain.AuditLog;
import xyz.jigproject.geopulse.domain.MonitorEvent;
import xyz.jigproject.geopulse.domain.NetworkLink;
import xyz.jigproject.geopulse.domain.NetworkNode;
import xyz.jigproject.geopulse.domain.RoutingPath;
import xyz.jigproject.geopulse.event.MonitorEventBroadcaster.NetworkStreamEvent;
import xyz.jigproject.geopulse.excel.ReportDtos;
import xyz.jigproject.geopulse.excel.StreamingExcelExporter;
import xyz.jigproject.geopulse.repository.*;

import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class NetworkService {

    private final NetworkNodeRepository nodeRepo;
    private final NetworkLinkRepository linkRepo;
    private final MonitorEventRepository eventRepo;
    private final AuditLogRepository auditRepo;
    private final RoutingPathRepository routingRepo;
    private final SpatialRouteDao spatialDao;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public NetworkService(
            NetworkNodeRepository nodeRepo,
            NetworkLinkRepository linkRepo,
            MonitorEventRepository eventRepo,
            AuditLogRepository auditRepo,
            RoutingPathRepository routingRepo,
            SpatialRouteDao spatialDao,
            ApplicationEventPublisher eventPublisher
    ) {
        this.nodeRepo = nodeRepo;
        this.linkRepo = linkRepo;
        this.eventRepo = eventRepo;
        this.auditRepo = auditRepo;
        this.routingRepo = routingRepo;
        this.spatialDao = spatialDao;
        this.eventPublisher = eventPublisher;
    }

    public List<NetworkNode> listNodes(String status, String type, String region, String q) {
        String s = status == null ? "" : status.trim().toUpperCase();
        String t = type == null ? "" : type.trim().toUpperCase();
        String reg = region == null ? "" : region.trim().toLowerCase();
        String query = q == null ? "" : q.trim().toLowerCase();

        return nodeRepo.findAllByOrderByIdAsc().stream()
                .filter(n -> s.isEmpty() || "ALL".equals(s) || s.equalsIgnoreCase(n.getStatus()))
                .filter(n -> t.isEmpty() || "ALL".equals(t) || t.equalsIgnoreCase(n.getNodeType()))
                .filter(n -> reg.isEmpty() || "all".equals(reg) || n.getRegion().toLowerCase().contains(reg))
                .filter(n -> query.isEmpty()
                        || n.getName().toLowerCase().contains(query)
                        || n.getCode().toLowerCase().contains(query)
                        || n.getRegion().toLowerCase().contains(query)
                        || n.getIpAddress().toLowerCase().contains(query)
                        || (n.getDescription() != null && n.getDescription().toLowerCase().contains(query)))
                .collect(Collectors.toList());
    }

    public List<NetworkLink> listLinks() {
        return linkRepo.findAllByOrderByIdAsc();
    }

    public List<MonitorEvent> listRecentEvents() {
        return eventRepo.findTop60ByOrderByIdDesc();
    }

    public List<AuditLog> listAuditLogs(String action, String targetType, String q) {
        String act = action == null ? "" : action.trim().toUpperCase();
        String tt = targetType == null ? "" : targetType.trim().toUpperCase();
        String query = q == null ? "" : q.trim().toLowerCase();
        return auditRepo.findTop100ByOrderByIdDesc().stream()
                .filter(a -> act.isEmpty() || "ALL".equals(act) || act.equalsIgnoreCase(a.getAction()))
                .filter(a -> tt.isEmpty() || "ALL".equals(tt) || tt.equalsIgnoreCase(a.getTargetType()))
                .filter(a -> query.isEmpty()
                        || (a.getTargetName() != null && a.getTargetName().toLowerCase().contains(query))
                        || (a.getTargetCode() != null && a.getTargetCode().toLowerCase().contains(query))
                        || (a.getSummary() != null && a.getSummary().toLowerCase().contains(query))
                        || (a.getChangesDetail() != null && a.getChangesDetail().toLowerCase().contains(query)))
                .collect(Collectors.toList());
    }

    public Map<String, Object> getNodeDetail(Long nodeId) {
        NetworkNode node = nodeRepo.findById(nodeId)
                .orElseThrow(() -> new IllegalArgumentException("시설물을 찾을 수 없습니다: " + nodeId));
        List<NetworkLink> connectedLinks = linkRepo.findBySourceNodeIdOrTargetNodeId(nodeId, nodeId);
        Map<Long, NetworkNode> nodeMap = nodeRepo.findAll().stream().collect(Collectors.toMap(NetworkNode::getId, n -> n));

        List<Map<String, Object>> linkInfos = new ArrayList<>();
        for (NetworkLink l : connectedLinks) {
            Long peerId = Objects.equals(l.getSourceNodeId(), nodeId) ? l.getTargetNodeId() : l.getSourceNodeId();
            NetworkNode peer = nodeMap.get(peerId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.getId());
            m.put("code", l.getCode());
            m.put("name", l.getName());
            m.put("peerId", peerId);
            m.put("peerName", peer != null ? peer.getName() : "#" + peerId);
            m.put("distanceKm", l.getDistanceKm());
            m.put("bandwidthMbps", l.getBandwidthMbps());
            m.put("usedMbps", l.getUsedMbps());
            m.put("status", l.getStatus());
            linkInfos.add(m);
        }

        List<AuditLog> history = auditRepo.findTop50ByTargetTypeAndTargetIdOrderByIdDesc("NODE", nodeId);
        List<Map<String, Object>> traversingRoutes = listRoutingPathsWithLiveStatus().stream()
                .filter(rp -> {
                    @SuppressWarnings("unchecked")
                    List<Long> pIds = (List<Long>) rp.get("primaryHopIds");
                    @SuppressWarnings("unchecked")
                    List<Long> bIds = (List<Long>) rp.get("backupHopIds");
                    return (pIds != null && pIds.contains(nodeId)) || (bIds != null && bIds.contains(nodeId));
                })
                .collect(Collectors.toList());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("node", node);
        out.put("connectedLinks", linkInfos);
        out.put("auditLogs", history);
        out.put("routingPaths", traversingRoutes);
        return out;
    }

    public List<Map<String, Object>> listRoutingPathsWithLiveStatus() {
        List<RoutingPath> rawList = routingRepo.findAllByOrderByIdAsc();
        Map<Long, NetworkNode> nodeMap = nodeRepo.findAll().stream()
                .collect(Collectors.toMap(NetworkNode::getId, n -> n));
        List<NetworkLink> allLinks = linkRepo.findAll();

        List<Map<String, Object>> result = new ArrayList<>();
        for (RoutingPath rp : rawList) {
            List<Long> primaryIds = parseLongList(rp.getPrimaryHopIds());
            List<Long> backupIds = parseLongList(rp.getBackupHopIds());

            Map<String, Object> primaryEval = evaluateHopChain(primaryIds, nodeMap, allLinks);
            Map<String, Object> backupEval = evaluateHopChain(backupIds, nodeMap, allLinks);

            boolean primaryHealthy = Boolean.TRUE.equals(primaryEval.get("healthy"));
            boolean backupHealthy = !backupIds.isEmpty() && Boolean.TRUE.equals(backupEval.get("healthy"));

            String routingState = primaryHealthy
                    ? "PRIMARY_ACTIVE"
                    : (backupHealthy ? "FAILOVER_BACKUP" : "BOTH_DOWN");

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", rp.getId());
            item.put("code", rp.getCode());
            item.put("name", rp.getName());
            item.put("protocol", rp.getProtocol());
            item.put("serviceType", rp.getServiceType());
            item.put("metric", rp.getMetric());
            item.put("description", rp.getDescription());
            item.put("sourceNodeId", rp.getSourceNodeId());
            item.put("targetNodeId", rp.getTargetNodeId());
            item.put("routingState", routingState);
            item.put("primaryHopIds", primaryIds);
            item.put("backupHopIds", backupIds);
            item.put("primary", primaryEval);
            item.put("backup", backupEval);
            result.add(item);
        }
        return result;
    }

    private Map<String, Object> evaluateHopChain(List<Long> hopIds, Map<Long, NetworkNode> nodeMap, List<NetworkLink> allLinks) {
        List<Map<String, Object>> hops = new ArrayList<>();
        List<Long> linkIds = new ArrayList<>();
        double totalKm = 0.0;
        int estLatency = 0;
        boolean healthy = true;
        String brokenAtName = null;

        for (int i = 0; i < hopIds.size(); i++) {
            NetworkNode n = nodeMap.get(hopIds.get(i));
            if (n == null) {
                healthy = false;
                continue;
            }
            NetworkLink seg = null;
            if (i > 0) {
                Long prevId = hopIds.get(i - 1);
                for (NetworkLink l : allLinks) {
                    if ((Objects.equals(l.getSourceNodeId(), prevId) && Objects.equals(l.getTargetNodeId(), n.getId()))
                            || (Objects.equals(l.getSourceNodeId(), n.getId()) && Objects.equals(l.getTargetNodeId(), prevId))) {
                        seg = l;
                        break;
                    }
                }
            }
            double segKm = (seg != null && seg.getDistanceKm() != null) ? seg.getDistanceKm() : 0.0;
            totalKm = Math.round((totalKm + segKm) * 100.0) / 100.0;
            if (seg != null) linkIds.add(seg.getId());

            if ("DOWN".equals(n.getStatus()) || (seg != null && "DOWN".equals(seg.getStatus()))) {
                healthy = false;
                if (brokenAtName == null) brokenAtName = n.getName();
            } else {
                estLatency += Math.max(3, (n.getLatencyMs() != null ? n.getLatencyMs() : 8) / 2 + 2);
            }

            Map<String, Object> h = new LinkedHashMap<>();
            h.put("hop", i + 1);
            h.put("nodeId", n.getId());
            h.put("code", n.getCode());
            h.put("name", n.getName());
            h.put("region", n.getRegion());
            h.put("ipAddress", n.getIpAddress());
            h.put("status", n.getStatus());
            h.put("lng", n.getLongitude());
            h.put("lat", n.getLatitude());
            h.put("segmentKm", segKm);
            hops.add(h);
        }

        Map<String, Object> eval = new LinkedHashMap<>();
        eval.put("healthy", healthy && !hops.isEmpty());
        eval.put("brokenAtName", brokenAtName);
        eval.put("totalKm", totalKm);
        eval.put("estLatencyMs", estLatency);
        eval.put("hopCount", hops.size());
        eval.put("linkIds", linkIds);
        eval.put("hops", hops);
        return eval;
    }

    public List<Long> parseLongList(String json) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyList();
        try {
            return objectMapper.readValue(json, new TypeReference<List<Long>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    public List<Map<String, Object>> findNodesWithinRadius(double lng, double lat, double radiusMeters) {
        double clamped = Math.max(200.0, Math.min(50000.0, radiusMeters));
        return spatialDao.findNodesWithinRadius(lng, lat, clamped);
    }

    public Map<String, Object> buildSnapshot(boolean autoSimulationEnabled, int diagnosticQueueSize) {
        List<NetworkNode> nodes = nodeRepo.findAllByOrderByIdAsc();
        List<NetworkLink> links = linkRepo.findAllByOrderByIdAsc();
        List<MonitorEvent> events = eventRepo.findTop60ByOrderByIdDesc();
        List<AuditLog> audits = auditRepo.findTop100ByOrderByIdDesc();
        List<Map<String, Object>> routingPaths = listRoutingPathsWithLiveStatus();

        long normal = nodes.stream().filter(n -> "NORMAL".equals(n.getStatus())).count();
        long warning = nodes.stream().filter(n -> "WARNING".equals(n.getStatus())).count();
        long down = nodes.stream().filter(n -> "DOWN".equals(n.getStatus())).count();
        double totalKm = Math.round(links.stream().mapToDouble(l -> l.getDistanceKm() != null ? l.getDistanceKm() : 0.0).sum() * 100.0) / 100.0;

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalNodes", nodes.size());
        stats.put("normalNodes", normal);
        stats.put("warningNodes", warning);
        stats.put("downNodes", down);
        stats.put("totalLinks", links.size());
        stats.put("totalDistanceKm", totalKm);
        stats.put("autoSimulation", autoSimulationEnabled);
        stats.put("diagnosticQueueSize", diagnosticQueueSize);
        stats.put("auditCount", audits.size());
        stats.put("routingCount", routingPaths.size());

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("stats", stats);
        snapshot.put("nodes", nodes);
        snapshot.put("links", links);
        snapshot.put("events", events);
        snapshot.put("auditLogs", audits);
        snapshot.put("routingPaths", routingPaths);
        snapshot.put("serverTime", LocalDateTime.now().toString());
        return snapshot;
    }

    @Transactional
    public NetworkNode createNode(NetworkNode req) {
        return createNode(req, true);
    }

    @Transactional
    public NetworkNode createNode(NetworkNode req, boolean recordAudit) {
        if (req.getCode() == null || req.getCode().trim().isEmpty()) {
            req.setCode("FAC-" + (1000 + new Random().nextInt(9000)));
        }
        if (req.getStatus() == null || req.getStatus().isEmpty()) {
            req.setStatus("NORMAL");
        }
        if (req.getLatencyMs() == null) req.setLatencyMs(10);
        if (req.getCpuUsage() == null) req.setCpuUsage(25);
        req.setUpdatedAt(LocalDateTime.now());

        NetworkNode saved = nodeRepo.save(req);
        spatialDao.updateNodeGeometry(saved.getId(), saved.getLongitude(), saved.getLatitude());

        String detail = String.format("유형=%s, 권역=%s, IP=%s, 좌표=(%.5f, %.5f)",
                saved.getNodeType(), saved.getRegion(), saved.getIpAddress(), saved.getLongitude(), saved.getLatitude());
        recordEvent("INFO", "INFO", saved, null,
                String.format("[%s] 신규 시설물이 지도(%.5f, %.5f)에 등록되었습니다.", saved.getName(), saved.getLatitude(), saved.getLongitude()),
                null, saved.getLongitude(), saved.getLatitude());

        if (recordAudit) {
            recordAudit("CREATE", "NODE", saved.getId(), saved.getCode(), saved.getName(),
                    String.format("시설물 [%s] 신규 생성", saved.getName()), detail);
        }
        return saved;
    }

    @Transactional
    public NetworkNode updateNode(Long nodeId, NetworkNode req) {
        NetworkNode node = nodeRepo.findById(nodeId)
                .orElseThrow(() -> new IllegalArgumentException("시설물을 찾을 수 없습니다: " + nodeId));

        List<String> diffs = new ArrayList<>();
        if (req.getName() != null && !req.getName().trim().isEmpty() && !req.getName().trim().equals(node.getName())) {
            diffs.add(String.format("시설물명: %s → %s", node.getName(), req.getName().trim()));
            node.setName(req.getName().trim());
        }
        if (req.getNodeType() != null && !req.getNodeType().trim().isEmpty() && !req.getNodeType().trim().equals(node.getNodeType())) {
            diffs.add(String.format("유형: %s → %s", node.getNodeType(), req.getNodeType().trim()));
            node.setNodeType(req.getNodeType().trim());
        }
        if (req.getRegion() != null && !req.getRegion().trim().isEmpty() && !req.getRegion().trim().equals(node.getRegion())) {
            diffs.add(String.format("권역: %s → %s", node.getRegion(), req.getRegion().trim()));
            node.setRegion(req.getRegion().trim());
        }
        if (req.getIpAddress() != null && !req.getIpAddress().trim().isEmpty() && !req.getIpAddress().trim().equals(node.getIpAddress())) {
            diffs.add(String.format("IP: %s → %s", node.getIpAddress(), req.getIpAddress().trim()));
            node.setIpAddress(req.getIpAddress().trim());
        }
        if (req.getDescription() != null && !Objects.equals(req.getDescription().trim(), node.getDescription())) {
            diffs.add("설명 수정");
            node.setDescription(req.getDescription().trim());
        }

        boolean moved = false;
        if (req.getLongitude() != null && req.getLatitude() != null) {
            if (Math.abs(req.getLongitude() - node.getLongitude()) > 0.000001
                    || Math.abs(req.getLatitude() - node.getLatitude()) > 0.000001) {
                diffs.add(String.format("위치 이동: (%.5f, %.5f) → (%.5f, %.5f)",
                        node.getLongitude(), node.getLatitude(), req.getLongitude(), req.getLatitude()));
                node.setLongitude(req.getLongitude());
                node.setLatitude(req.getLatitude());
                moved = true;
            }
        }

        node.setUpdatedAt(LocalDateTime.now());
        NetworkNode saved = nodeRepo.save(node);

        if (moved) {
            spatialDao.updateNodeGeometry(saved.getId(), saved.getLongitude(), saved.getLatitude());
            recalculateConnectedLinksGeometry(saved);
        }

        if (!diffs.isEmpty()) {
            String changeText = String.join(" | ", diffs);
            recordAudit("UPDATE", "NODE", saved.getId(), saved.getCode(), saved.getName(),
                    String.format("시설물 [%s] 정보 수정 (%d개 항목)", saved.getName(), diffs.size()), changeText);
            recordEvent("INFO", "INFO", saved, null,
                    String.format("[%s] 시설물 정보 수정 완료 — %s", saved.getName(), changeText),
                    moved ? "연결 회선 PostGIS 실거리 자동 재계산 완료" : null, saved.getLongitude(), saved.getLatitude());
        }
        return saved;
    }

    private void recalculateConnectedLinksGeometry(NetworkNode movedNode) {
        List<NetworkLink> links = linkRepo.findBySourceNodeIdOrTargetNodeId(movedNode.getId(), movedNode.getId());
        for (NetworkLink link : links) {
            List<List<Double>> pts = new ArrayList<>(parseWaypoints(link.getWaypointsJson()));
            if (pts.size() < 2) {
                Optional<NetworkNode> src = nodeRepo.findById(link.getSourceNodeId());
                Optional<NetworkNode> dst = nodeRepo.findById(link.getTargetNodeId());
                if (src.isEmpty() || dst.isEmpty()) continue;
                pts = new ArrayList<>(Arrays.asList(
                        Arrays.asList(src.get().getLongitude(), src.get().getLatitude()),
                        Arrays.asList(dst.get().getLongitude(), dst.get().getLatitude())
                ));
            } else {
                if (Objects.equals(link.getSourceNodeId(), movedNode.getId())) {
                    pts.set(0, Arrays.asList(movedNode.getLongitude(), movedNode.getLatitude()));
                }
                if (Objects.equals(link.getTargetNodeId(), movedNode.getId())) {
                    pts.set(pts.size() - 1, Arrays.asList(movedNode.getLongitude(), movedNode.getLatitude()));
                }
            }
            try {
                link.setWaypointsJson(objectMapper.writeValueAsString(pts));
            } catch (Exception ignored) {}
            link.setUpdatedAt(LocalDateTime.now());
            linkRepo.save(link);
            double km = spatialDao.updateLinkGeometryAndDistance(link.getId(), buildLineStringWkt(pts));
            link.setDistanceKm(km);
        }
    }

    @Transactional
    public NetworkNode updateNodeStatus(Long nodeId, String status, int latencyMs, int cpuUsage, String customMsg) {
        NetworkNode node = nodeRepo.findById(nodeId)
                .orElseThrow(() -> new IllegalArgumentException("시설물을 찾을 수 없습니다: " + nodeId));
        String prevStatus = node.getStatus();
        node.setStatus(status);
        node.setLatencyMs(latencyMs);
        node.setCpuUsage(cpuUsage);
        node.setUpdatedAt(LocalDateTime.now());
        nodeRepo.save(node);

        syncConnectedLinksForNode(node);

        if (!Objects.equals(prevStatus, status)) {
            List<String> impacted = computeBlastRadius(node.getId());
            String impactText = impacted.isEmpty() ? "단독 거점 영향" : "연계 영향 거점: " + String.join(", ", impacted);
            String severity = "DOWN".equals(status) ? "CRITICAL" : ("WARNING".equals(status) ? "WARN" : "INFO");
            String eventType = "DOWN".equals(status) ? "FAULT" : ("WARNING".equals(status) ? "WARNING" : "RECOVERED");
            String msg = customMsg != null ? customMsg : (
                    "DOWN".equals(status)
                            ? String.format("[%s] 응답 타임아웃 및 패킷 손실 감지 (장애 상태 전환)", node.getName())
                            : "WARNING".equals(status)
                            ? String.format("[%s] 응답 지연(%dms) 및 CPU(%d%%) 임계치 초과", node.getName(), latencyMs, cpuUsage)
                            : String.format("[%s] 상태 정상 복구 완료 (응답 %dms)", node.getName(), latencyMs)
            );
            recordEvent(eventType, severity, node, null, msg, impactText, node.getLongitude(), node.getLatitude());
        }
        return node;
    }

    @Transactional
    public void deleteNode(Long nodeId) {
        NetworkNode node = nodeRepo.findById(nodeId)
                .orElseThrow(() -> new IllegalArgumentException("시설물을 찾을 수 없습니다: " + nodeId));
        List<NetworkLink> connected = linkRepo.findBySourceNodeIdOrTargetNodeId(nodeId, nodeId);
        linkRepo.deleteAll(connected);
        nodeRepo.delete(node);

        String detail = String.format("유형=%s, 권역=%s, IP=%s, 연계 삭제 회선=%d건",
                node.getNodeType(), node.getRegion(), node.getIpAddress(), connected.size());
        recordAudit("DELETE", "NODE", nodeId, node.getCode(), node.getName(),
                String.format("시설물 [%s] 삭제 (연결 회선 %d건 함께 삭제)", node.getName(), connected.size()), detail);
        recordEvent("INFO", "INFO", null, null,
                String.format("[%s] 시설물 및 연결 회선 %d건이 삭제되었습니다.", node.getName(), connected.size()),
                null, null, null);
    }

    @Transactional
    public NetworkLink createLink(Long sourceId, Long targetId, String name, Integer bandwidthMbps, List<List<Double>> customWaypoints) {
        return createLink(sourceId, targetId, name, bandwidthMbps, customWaypoints, true);
    }

    @Transactional
    public NetworkLink createLink(Long sourceId, Long targetId, String name, Integer bandwidthMbps, List<List<Double>> customWaypoints, boolean recordAudit) {
        if (Objects.equals(sourceId, targetId)) {
            throw new IllegalArgumentException("출발 시설물과 도착 시설물은 서로 달라야 합니다.");
        }
        NetworkNode src = nodeRepo.findById(sourceId)
                .orElseThrow(() -> new IllegalArgumentException("출발 시설물을 찾을 수 없습니다."));
        NetworkNode dst = nodeRepo.findById(targetId)
                .orElseThrow(() -> new IllegalArgumentException("도착 시설물을 찾을 수 없습니다."));

        List<List<Double>> pts = new ArrayList<>();
        if (customWaypoints != null && customWaypoints.size() >= 2) {
            pts.addAll(customWaypoints);
        } else {
            pts.add(Arrays.asList(src.getLongitude(), src.getLatitude()));
            double midLng = (src.getLongitude() + dst.getLongitude()) / 2.0;
            double midLat = (src.getLatitude() + dst.getLatitude()) / 2.0;
            pts.add(Arrays.asList(midLng, midLat));
            pts.add(Arrays.asList(dst.getLongitude(), dst.getLatitude()));
        }

        NetworkLink link = new NetworkLink();
        link.setCode("LNK-" + (1000 + new Random().nextInt(9000)));
        link.setName((name != null && !name.trim().isEmpty()) ? name.trim() : src.getName() + " ↔ " + dst.getName());
        link.setSourceNodeId(sourceId);
        link.setTargetNodeId(targetId);
        int bw = (bandwidthMbps != null && bandwidthMbps > 0) ? bandwidthMbps : 1000;
        link.setBandwidthMbps(bw);
        link.setUsedMbps((int) Math.round(bw * (0.2 + Math.random() * 0.35)));
        link.setStatus(("DOWN".equals(src.getStatus()) || "DOWN".equals(dst.getStatus())) ? "DOWN" : "NORMAL");
        try {
            link.setWaypointsJson(objectMapper.writeValueAsString(pts));
        } catch (Exception e) {
            link.setWaypointsJson("[]");
        }
        link.setUpdatedAt(LocalDateTime.now());

        NetworkLink saved = linkRepo.save(link);
        String wkt = buildLineStringWkt(pts);
        double km = spatialDao.updateLinkGeometryAndDistance(saved.getId(), wkt);
        saved.setDistanceKm(km);

        recordEvent("INFO", "INFO", null, saved,
                String.format("[%s] 회선 생성 완료 (PostGIS 거리: %.2f km, %d Mbps)", saved.getName(), km, bw),
                null, null, null);
        if (recordAudit) {
            recordAudit("CREATE", "LINK", saved.getId(), saved.getCode(), saved.getName(),
                    String.format("회선 [%s] 신규 연결", saved.getName()),
                    String.format("구간: %s ↔ %s | 거리: %.2f km | 대역폭: %d Mbps", src.getName(), dst.getName(), km, bw));
        }
        return saved;
    }

    @Transactional
    public NetworkLink updateLink(Long linkId, String name, Integer bandwidthMbps) {
        NetworkLink link = linkRepo.findById(linkId)
                .orElseThrow(() -> new IllegalArgumentException("회선을 찾을 수 없습니다: " + linkId));
        List<String> diffs = new ArrayList<>();
        if (name != null && !name.trim().isEmpty() && !name.trim().equals(link.getName())) {
            diffs.add(String.format("회선명: %s → %s", link.getName(), name.trim()));
            link.setName(name.trim());
        }
        if (bandwidthMbps != null && bandwidthMbps > 0 && !bandwidthMbps.equals(link.getBandwidthMbps())) {
            diffs.add(String.format("대역폭: %d → %d Mbps", link.getBandwidthMbps(), bandwidthMbps));
            link.setBandwidthMbps(bandwidthMbps);
            if (link.getUsedMbps() > bandwidthMbps) link.setUsedMbps((int) (bandwidthMbps * 0.6));
        }
        link.setUpdatedAt(LocalDateTime.now());
        NetworkLink saved = linkRepo.save(link);
        if (!diffs.isEmpty()) {
            recordAudit("UPDATE", "LINK", saved.getId(), saved.getCode(), saved.getName(),
                    String.format("회선 [%s] 정보 수정", saved.getName()), String.join(" | ", diffs));
        }
        return saved;
    }

    @Transactional
    public void deleteLink(Long linkId) {
        NetworkLink link = linkRepo.findById(linkId)
                .orElseThrow(() -> new IllegalArgumentException("회선을 찾을 수 없습니다: " + linkId));
        linkRepo.delete(link);
        recordAudit("DELETE", "LINK", linkId, link.getCode(), link.getName(),
                String.format("회선 [%s] 삭제", link.getName()),
                String.format("거리=%.2f km, 대역폭=%d Mbps", link.getDistanceKm(), link.getBandwidthMbps()));
    }

    public void syncConnectedLinksForNode(NetworkNode changedNode) {
        List<NetworkLink> links = linkRepo.findBySourceNodeIdOrTargetNodeId(changedNode.getId(), changedNode.getId());
        if (links.isEmpty()) return;
        Map<Long, NetworkNode> nodeMap = nodeRepo.findAll().stream().collect(Collectors.toMap(NetworkNode::getId, n -> n));
        for (NetworkLink link : links) {
            NetworkNode a = nodeMap.get(link.getSourceNodeId());
            NetworkNode b = nodeMap.get(link.getTargetNodeId());
            if (a == null || b == null) continue;
            if ("DOWN".equals(a.getStatus()) || "DOWN".equals(b.getStatus())) {
                link.setStatus("DOWN");
            } else if ("WARNING".equals(a.getStatus()) || "WARNING".equals(b.getStatus())) {
                link.setStatus("DEGRADED");
            } else {
                link.setStatus("NORMAL");
            }
            link.setUpdatedAt(LocalDateTime.now());
        }
        linkRepo.saveAll(links);
    }

    public List<String> computeBlastRadius(Long originNodeId) {
        Map<Long, NetworkNode> nodeMap = nodeRepo.findAll().stream().collect(Collectors.toMap(NetworkNode::getId, n -> n));
        List<NetworkLink> allLinks = linkRepo.findAll();
        Set<Long> visited = new HashSet<>();
        visited.add(originNodeId);
        List<String> affected = new ArrayList<>();
        traverseAffected(originNodeId, 0, 2, allLinks, nodeMap, visited, affected);
        return affected;
    }

    private void traverseAffected(Long currentId, int depth, int maxDepth, List<NetworkLink> allLinks,
                                  Map<Long, NetworkNode> nodeMap, Set<Long> visited, List<String> affected) {
        if (depth >= maxDepth) return;
        for (NetworkLink l : allLinks) {
            Long neighborId = null;
            if (Objects.equals(l.getSourceNodeId(), currentId)) neighborId = l.getTargetNodeId();
            else if (Objects.equals(l.getTargetNodeId(), currentId)) neighborId = l.getSourceNodeId();

            if (neighborId != null && !visited.contains(neighborId)) {
                visited.add(neighborId);
                NetworkNode nb = nodeMap.get(neighborId);
                if (nb != null) {
                    if (depth == 0 || !"NORMAL".equals(nb.getStatus())) {
                        affected.add(nb.getName());
                    }
                    if (!"NORMAL".equals(nb.getStatus())) {
                        traverseAffected(neighborId, depth + 1, maxDepth, allLinks, nodeMap, visited, affected);
                    }
                }
            }
        }
    }

    public List<Map<String, Object>> findShortestRoutes(Long fromId, Long toId) {
        List<Map<String, Object>> raw = spatialDao.findShortestPaths(fromId, toId, 11);
        Map<Long, String> nodeNames = nodeRepo.findAll().stream()
                .collect(Collectors.toMap(NetworkNode::getId, NetworkNode::getName));
        for (Map<String, Object> r : raw) {
            @SuppressWarnings("unchecked")
            List<Long> nIds = (List<Long>) r.get("nodeIds");
            List<String> names = nIds.stream()
                    .map(id -> nodeNames.getOrDefault(id, "#" + id))
                    .collect(Collectors.toList());
            r.put("nodeNames", names);
        }
        return raw;
    }

    public MonitorEvent recordEvent(String eventType, String severity, NetworkNode node, NetworkLink link,
                                    String message, String affectedSummary, Double faultLng, Double faultLat) {
        MonitorEvent ev = new MonitorEvent();
        ev.setEventType(eventType);
        ev.setSeverity(severity);
        if (node != null) {
            ev.setNodeId(node.getId());
            ev.setNodeName(node.getName());
        }
        if (link != null) {
            ev.setLinkId(link.getId());
            ev.setLinkName(link.getName());
        }
        ev.setMessage(message);
        ev.setAffectedSummary(affectedSummary);
        ev.setFaultLng(faultLng);
        ev.setFaultLat(faultLat);
        ev.setCreatedAt(LocalDateTime.now());
        return eventRepo.save(ev);
    }

    public AuditLog recordAudit(String action, String targetType, Long targetId, String targetCode,
                                String targetName, String summary, String changesDetail) {
        AuditLog log = new AuditLog();
        log.setAction(action);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        log.setTargetCode(targetCode);
        log.setTargetName(targetName);
        log.setActor("관제 운영자");
        log.setSummary(summary);
        log.setChangesDetail(changesDetail);
        log.setCreatedAt(LocalDateTime.now());
        return auditRepo.save(log);
    }

    public void publishStreamUpdate(String eventName, Object payload) {
        eventPublisher.publishEvent(new NetworkStreamEvent(eventName, payload));
    }

    public void exportExcelReport(OutputStream out) throws IOException {
        List<NetworkNode> nodes = nodeRepo.findAllByOrderByIdAsc();
        List<NetworkLink> links = linkRepo.findAllByOrderByIdAsc();
        List<MonitorEvent> events = eventRepo.findTop60ByOrderByIdDesc();
        List<AuditLog> audits = auditRepo.findTop100ByOrderByIdDesc();
        Map<Long, String> nodeNames = nodes.stream().collect(Collectors.toMap(NetworkNode::getId, NetworkNode::getName));
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

        List<ReportDtos.NodeReportRow> nodeRows = new ArrayList<>();
        for (NetworkNode n : nodes) {
            ReportDtos.NodeReportRow r = new ReportDtos.NodeReportRow();
            r.code = n.getCode();
            r.name = n.getName();
            r.nodeType = n.getNodeType();
            r.region = n.getRegion();
            r.ipAddress = n.getIpAddress();
            r.status = n.getStatus();
            r.latencyMs = n.getLatencyMs();
            r.cpuUsage = n.getCpuUsage();
            r.longitude = n.getLongitude();
            r.latitude = n.getLatitude();
            nodeRows.add(r);
        }

        List<ReportDtos.LinkReportRow> linkRows = new ArrayList<>();
        for (NetworkLink l : links) {
            ReportDtos.LinkReportRow r = new ReportDtos.LinkReportRow();
            r.code = l.getCode();
            r.name = l.getName();
            r.sourceName = nodeNames.getOrDefault(l.getSourceNodeId(), String.valueOf(l.getSourceNodeId()));
            r.targetName = nodeNames.getOrDefault(l.getTargetNodeId(), String.valueOf(l.getTargetNodeId()));
            r.distanceKm = l.getDistanceKm();
            r.bandwidthMbps = l.getBandwidthMbps();
            r.usedMbps = l.getUsedMbps();
            r.status = l.getStatus();
            linkRows.add(r);
        }

        List<ReportDtos.EventReportRow> eventRows = new ArrayList<>();
        for (MonitorEvent e : events) {
            ReportDtos.EventReportRow r = new ReportDtos.EventReportRow();
            r.createdAt = e.getCreatedAt() != null ? e.getCreatedAt().format(fmt) : "";
            r.eventType = e.getEventType();
            r.severity = e.getSeverity();
            r.nodeName = e.getNodeName() != null ? e.getNodeName() : "-";
            r.linkName = e.getLinkName() != null ? e.getLinkName() : "-";
            r.message = e.getMessage();
            r.affectedSummary = e.getAffectedSummary() != null ? e.getAffectedSummary() : "-";
            eventRows.add(r);
        }

        List<ReportDtos.AuditReportRow> auditRows = new ArrayList<>();
        for (AuditLog a : audits) {
            ReportDtos.AuditReportRow r = new ReportDtos.AuditReportRow();
            r.createdAt = a.getCreatedAt() != null ? a.getCreatedAt().format(fmt) : "";
            r.action = a.getAction();
            r.targetType = a.getTargetType();
            r.targetCode = a.getTargetCode() != null ? a.getTargetCode() : "-";
            r.targetName = a.getTargetName() != null ? a.getTargetName() : "-";
            r.actor = a.getActor();
            r.summary = a.getSummary();
            r.changesDetail = a.getChangesDetail() != null ? a.getChangesDetail() : "-";
            auditRows.add(r);
        }

        StreamingExcelExporter exporter = new StreamingExcelExporter();
        exporter.addSheet("시설물 현황", nodeRows, ReportDtos.NodeReportRow.class);
        exporter.addSheet("연결 회선 현황", linkRows, ReportDtos.LinkReportRow.class);
        exporter.addSheet("실시간 장애·진단 이력", eventRows, ReportDtos.EventReportRow.class);
        exporter.addSheet("생성·수정·삭제 이력", auditRows, ReportDtos.AuditReportRow.class);
        exporter.writeAndClose(out);
    }

    public String buildLineStringWkt(List<List<Double>> pts) {
        StringBuilder sb = new StringBuilder("LINESTRING(");
        for (int i = 0; i < pts.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(pts.get(i).get(0)).append(" ").append(pts.get(i).get(1));
        }
        sb.append(")");
        return sb.toString();
    }

    public List<List<Double>> parseWaypoints(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<List<List<Double>>>() {});
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
