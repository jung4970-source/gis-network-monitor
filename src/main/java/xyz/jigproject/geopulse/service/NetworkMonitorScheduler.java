package xyz.jigproject.geopulse.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import xyz.jigproject.geopulse.domain.NetworkLink;
import xyz.jigproject.geopulse.domain.NetworkNode;
import xyz.jigproject.geopulse.repository.NetworkLinkRepository;
import xyz.jigproject.geopulse.repository.NetworkNodeRepository;

import javax.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Multi-threaded (ThreadPoolExecutor) virtual polling scheduler.
 * Does NOT touch real networks — safely generates realistic telemetry jitter,
 * random fault/warning incidents, and automatic recovery events for live GIS presentation.
 */
@Service
public class NetworkMonitorScheduler {

    private static final Logger log = LoggerFactory.getLogger(NetworkMonitorScheduler.class);

    private final NetworkNodeRepository nodeRepo;
    private final NetworkLinkRepository linkRepo;
    private final NetworkService networkService;
    private final DiagnosticQueueService diagnosticQueueService;

    private final AtomicBoolean autoSimulation = new AtomicBoolean(true);
    private final ThreadPoolExecutor pollExecutor = new ThreadPoolExecutor(
            4, 8, 60L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(64),
            r -> {
                Thread t = new Thread(r, "geopulse-poll-" + System.nanoTime() % 1000);
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.CallerRunsPolicy()
    );

    public NetworkMonitorScheduler(
            NetworkNodeRepository nodeRepo,
            NetworkLinkRepository linkRepo,
            NetworkService networkService,
            DiagnosticQueueService diagnosticQueueService
    ) {
        this.nodeRepo = nodeRepo;
        this.linkRepo = linkRepo;
        this.networkService = networkService;
        this.diagnosticQueueService = diagnosticQueueService;
    }

    @PreDestroy
    public void shutdown() {
        pollExecutor.shutdownNow();
    }

    public boolean isAutoSimulationEnabled() {
        return autoSimulation.get();
    }

    public boolean setAutoSimulation(boolean enabled) {
        autoSimulation.set(enabled);
        networkService.publishStreamUpdate("monitor-update",
                networkService.buildSnapshot(enabled, diagnosticQueueService.getQueueSize()));
        return enabled;
    }

    @Scheduled(fixedDelay = 4500, initialDelay = 4000)
    public void runVirtualPollingCycle() {
        if (!autoSimulation.get()) return;

        List<NetworkNode> nodes = nodeRepo.findAllByOrderByIdAsc();
        if (nodes.isEmpty()) return;

        long currentAbnormal = nodes.stream().filter(n -> !"NORMAL".equals(n.getStatus())).count();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();

        // Decide at most 1 status transition per cycle so the live dashboard feels lively yet readable
        Long transitionNodeId = null;
        String targetStatus = null;

        if (currentAbnormal >= 3) {
            // Recover one abnormal node
            List<NetworkNode> bad = new ArrayList<>();
            for (NetworkNode n : nodes) if (!"NORMAL".equals(n.getStatus())) bad.add(n);
            transitionNodeId = bad.get(rnd.nextInt(bad.size())).getId();
            targetStatus = "NORMAL";
        } else {
            double roll = rnd.nextDouble();
            if (currentAbnormal > 0 && roll < 0.36) {
                List<NetworkNode> bad = new ArrayList<>();
                for (NetworkNode n : nodes) if (!"NORMAL".equals(n.getStatus())) bad.add(n);
                transitionNodeId = bad.get(rnd.nextInt(bad.size())).getId();
                targetStatus = "NORMAL";
            } else if (roll > 0.56) {
                List<NetworkNode> healthy = new ArrayList<>();
                for (NetworkNode n : nodes) if ("NORMAL".equals(n.getStatus())) healthy.add(n);
                if (!healthy.isEmpty()) {
                    transitionNodeId = healthy.get(rnd.nextInt(healthy.size())).getId();
                    targetStatus = (rnd.nextDouble() < 0.52) ? "DOWN" : "WARNING";
                }
            }
        }

        final Long chosenId = transitionNodeId;
        final String chosenStatus = targetStatus;

        // Parallel virtual polling across nodes using ThreadPoolExecutor
        List<Future<?>> futures = new ArrayList<>();
        for (NetworkNode node : nodes) {
            futures.add(pollExecutor.submit(() -> {
                ThreadLocalRandom r = ThreadLocalRandom.current();
                if (Objects.equals(node.getId(), chosenId) && chosenStatus != null) {
                    int lat = "DOWN".equals(chosenStatus) ? 999 : ("WARNING".equals(chosenStatus) ? r.nextInt(85, 190) : r.nextInt(5, 18));
                    int cpu = "DOWN".equals(chosenStatus) ? 0 : ("WARNING".equals(chosenStatus) ? r.nextInt(82, 97) : r.nextInt(14, 48));
                    networkService.updateNodeStatus(node.getId(), chosenStatus, lat, cpu, null);
                } else if ("NORMAL".equals(node.getStatus())) {
                    node.setLatencyMs(r.nextInt(5, 22));
                    node.setCpuUsage(r.nextInt(15, 52));
                    node.setUpdatedAt(LocalDateTime.now());
                    nodeRepo.save(node);
                } else if ("WARNING".equals(node.getStatus())) {
                    node.setLatencyMs(r.nextInt(75, 185));
                    node.setCpuUsage(r.nextInt(78, 96));
                    node.setUpdatedAt(LocalDateTime.now());
                    nodeRepo.save(node);
                }
            }));
        }

        for (Future<?> f : futures) {
            try {
                f.get(3, TimeUnit.SECONDS);
            } catch (Exception ex) {
                log.debug("Virtual poll task error: {}", ex.getMessage());
            }
        }

        // Update simulated link bandwidth utilization slightly
        List<NetworkLink> links = linkRepo.findAll();
        for (NetworkLink l : links) {
            if ("DOWN".equals(l.getStatus())) {
                l.setUsedMbps(0);
            } else {
                int bw = l.getBandwidthMbps();
                int nextUsed = Math.max(50, Math.min((int) (bw * 0.92),
                        (l.getUsedMbps() == 0 ? (int) (bw * 0.3) : l.getUsedMbps()) + rnd.nextInt(-bw / 15, bw / 14)));
                l.setUsedMbps(nextUsed);
            }
        }
        linkRepo.saveAll(links);

        networkService.publishStreamUpdate("monitor-update",
                networkService.buildSnapshot(autoSimulation.get(), diagnosticQueueService.getQueueSize()));
    }

    public Map<String, Object> triggerRandomFault() {
        List<NetworkNode> healthy = new ArrayList<>();
        for (NetworkNode n : nodeRepo.findAllByOrderByIdAsc()) {
            if ("NORMAL".equals(n.getStatus())) healthy.add(n);
        }
        List<NetworkNode> pool = healthy.isEmpty() ? nodeRepo.findAllByOrderByIdAsc() : healthy;
        if (pool.isEmpty()) return networkService.buildSnapshot(autoSimulation.get(), diagnosticQueueService.getQueueSize());

        ThreadLocalRandom r = ThreadLocalRandom.current();
        NetworkNode target = pool.get(r.nextInt(pool.size()));
        String status = r.nextBoolean() ? "DOWN" : "WARNING";
        int lat = "DOWN".equals(status) ? 999 : r.nextInt(110, 210);
        int cpu = "DOWN".equals(status) ? 0 : r.nextInt(85, 98);
        String msg = "DOWN".equals(status)
                ? String.format("[%s] 시뮬레이션 장애 발생 — 백본 응답 단절 및 연계 회선 영향 전파", target.getName())
                : String.format("[%s] 시뮬레이션 경고 발생 — 트래픽 급증으로 지연 %dms / CPU %d%%", target.getName(), lat, cpu);

        networkService.updateNodeStatus(target.getId(), status, lat, cpu, msg);
        Map<String, Object> snap = networkService.buildSnapshot(autoSimulation.get(), diagnosticQueueService.getQueueSize());
        networkService.publishStreamUpdate("monitor-update", snap);
        return snap;
    }

    public Map<String, Object> recoverAll() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (NetworkNode n : nodeRepo.findAllByOrderByIdAsc()) {
            if (!"NORMAL".equals(n.getStatus())) {
                networkService.updateNodeStatus(n.getId(), "NORMAL", r.nextInt(6, 16), r.nextInt(16, 42),
                        String.format("[%s] 일괄 복구 명령으로 정상 상태 전환", n.getName()));
            }
        }
        Map<String, Object> snap = networkService.buildSnapshot(autoSimulation.get(), diagnosticQueueService.getQueueSize());
        networkService.publishStreamUpdate("monitor-update", snap);
        return snap;
    }
}
