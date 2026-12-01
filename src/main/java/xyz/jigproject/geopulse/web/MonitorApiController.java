package xyz.jigproject.geopulse.web;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import xyz.jigproject.geopulse.domain.NetworkLink;
import xyz.jigproject.geopulse.domain.NetworkNode;
import xyz.jigproject.geopulse.service.DiagnosticQueueService;
import xyz.jigproject.geopulse.service.NetworkMonitorScheduler;
import xyz.jigproject.geopulse.service.NetworkService;
import xyz.jigproject.geopulse.sse.SseEmitterRegistry;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api")
public class MonitorApiController {

    private final NetworkService networkService;
    private final NetworkMonitorScheduler scheduler;
    private final DiagnosticQueueService diagnosticQueueService;
    private final SseEmitterRegistry sseRegistry;

    public MonitorApiController(
            NetworkService networkService,
            NetworkMonitorScheduler scheduler,
            DiagnosticQueueService diagnosticQueueService,
            SseEmitterRegistry sseRegistry
    ) {
        this.networkService = networkService;
        this.scheduler = scheduler;
        this.diagnosticQueueService = diagnosticQueueService;
        this.sseRegistry = sseRegistry;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of(
                "ok", true,
                "service", "geopulse-gis-monitor",
                "sseClients", sseRegistry.activeCount(),
                "autoSimulation", scheduler.isAutoSimulationEnabled()
        );
    }

    @GetMapping("/snapshot")
    public Map<String, Object> snapshot() {
        return networkService.buildSnapshot(
                scheduler.isAutoSimulationEnabled(),
                diagnosticQueueService.getQueueSize()
        );
    }

    @GetMapping("/nodes")
    public List<NetworkNode> searchNodes(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String region,
            @RequestParam(required = false) String q
    ) {
        return networkService.listNodes(status, type, region, q);
    }

    @GetMapping("/nodes/{id}")
    public ResponseEntity<?> getNodeDetail(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(networkService.getNodeDetail(id));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/nodes/within-radius")
    public ResponseEntity<?> withinRadius(
            @RequestParam double lng,
            @RequestParam double lat,
            @RequestParam(defaultValue = "5000") double radiusMeters
    ) {
        List<Map<String, Object>> found = networkService.findNodesWithinRadius(lng, lat, radiusMeters);
        return ResponseEntity.ok(Map.of(
                "lng", lng,
                "lat", lat,
                "radiusMeters", radiusMeters,
                "count", found.size(),
                "nodes", found
        ));
    }

    @PostMapping("/nodes")
    public ResponseEntity<?> createNode(@RequestBody NetworkNode req) {
        if (req.getName() == null || req.getName().trim().isEmpty()
                || req.getLongitude() == null || req.getLatitude() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "시설물명과 좌표(경도/위도)는 필수입니다."));
        }
        if (req.getNodeType() == null || req.getNodeType().isEmpty()) req.setNodeType("EDGE_ROUTER");
        if (req.getRegion() == null || req.getRegion().isEmpty()) req.setRegion("서울 권역");
        if (req.getIpAddress() == null || req.getIpAddress().isEmpty()) {
            req.setIpAddress("10.10.99." + (10 + new Random().nextInt(230)));
        }
        NetworkNode saved = networkService.createNode(req);
        networkService.publishStreamUpdate("monitor-update",
                networkService.buildSnapshot(scheduler.isAutoSimulationEnabled(), diagnosticQueueService.getQueueSize()));
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    @PutMapping("/nodes/{id}")
    public ResponseEntity<?> updateNode(@PathVariable Long id, @RequestBody NetworkNode req) {
        try {
            NetworkNode saved = networkService.updateNode(id, req);
            networkService.publishStreamUpdate("monitor-update",
                    networkService.buildSnapshot(scheduler.isAutoSimulationEnabled(), diagnosticQueueService.getQueueSize()));
            return ResponseEntity.ok(saved);
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PutMapping("/nodes/{id}/status")
    public ResponseEntity<?> changeNodeStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        String status = String.valueOf(body.getOrDefault("status", "NORMAL")).toUpperCase();
        if (!List.of("NORMAL", "WARNING", "DOWN").contains(status)) {
            return ResponseEntity.badRequest().body(Map.of("error", "유효하지 않은 상태입니다."));
        }
        int lat = "DOWN".equals(status) ? 999 : ("WARNING".equals(status) ? 145 : 9);
        int cpu = "DOWN".equals(status) ? 0 : ("WARNING".equals(status) ? 91 : 24);
        NetworkNode updated = networkService.updateNodeStatus(id, status, lat, cpu, null);
        networkService.publishStreamUpdate("monitor-update",
                networkService.buildSnapshot(scheduler.isAutoSimulationEnabled(), diagnosticQueueService.getQueueSize()));
        return ResponseEntity.ok(updated);
    }

    @DeleteMapping("/nodes/{id}")
    public ResponseEntity<?> deleteNode(@PathVariable Long id) {
        networkService.deleteNode(id);
        networkService.publishStreamUpdate("monitor-update",
                networkService.buildSnapshot(scheduler.isAutoSimulationEnabled(), diagnosticQueueService.getQueueSize()));
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @PostMapping("/links")
    public ResponseEntity<?> createLink(@RequestBody Map<String, Object> body) {
        try {
            Long sourceId = ((Number) body.get("sourceNodeId")).longValue();
            Long targetId = ((Number) body.get("targetNodeId")).longValue();
            String name = body.get("name") == null ? "" : String.valueOf(body.get("name"));
            Integer bw = body.get("bandwidthMbps") == null ? 1000 : ((Number) body.get("bandwidthMbps")).intValue();
            NetworkLink saved = networkService.createLink(sourceId, targetId, name, bw, null);
            networkService.publishStreamUpdate("monitor-update",
                    networkService.buildSnapshot(scheduler.isAutoSimulationEnabled(), diagnosticQueueService.getQueueSize()));
            return ResponseEntity.status(HttpStatus.CREATED).body(saved);
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PutMapping("/links/{id}")
    public ResponseEntity<?> updateLink(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        try {
            String name = body.get("name") == null ? null : String.valueOf(body.get("name"));
            Integer bw = body.get("bandwidthMbps") == null ? null : ((Number) body.get("bandwidthMbps")).intValue();
            NetworkLink saved = networkService.updateLink(id, name, bw);
            networkService.publishStreamUpdate("monitor-update",
                    networkService.buildSnapshot(scheduler.isAutoSimulationEnabled(), diagnosticQueueService.getQueueSize()));
            return ResponseEntity.ok(saved);
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @DeleteMapping("/links/{id}")
    public ResponseEntity<?> deleteLink(@PathVariable Long id) {
        networkService.deleteLink(id);
        networkService.publishStreamUpdate("monitor-update",
                networkService.buildSnapshot(scheduler.isAutoSimulationEnabled(), diagnosticQueueService.getQueueSize()));
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @GetMapping("/audit-logs")
    public ResponseEntity<?> auditLogs(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String q
    ) {
        return ResponseEntity.ok(networkService.listAuditLogs(action, targetType, q));
    }

    @GetMapping("/routes/shortest")
    public ResponseEntity<?> shortestRoutes(@RequestParam Long fromId, @RequestParam Long toId) {
        if (Objects.equals(fromId, toId)) {
            return ResponseEntity.badRequest().body(Map.of("error", "출발 거점과 도착 거점이 동일합니다."));
        }
        List<Map<String, Object>> paths = networkService.findShortestRoutes(fromId, toId);
        return ResponseEntity.ok(Map.of("fromId", fromId, "toId", toId, "count", paths.size(), "paths", paths));
    }

    @GetMapping("/routing-paths")
    public ResponseEntity<?> listRoutingPaths() {
        return ResponseEntity.ok(networkService.listRoutingPathsWithLiveStatus());
    }

    @PostMapping("/diagnostics/trace")
    public ResponseEntity<?> enqueueTraceroute(@RequestBody Map<String, Object> body) {
        try {
            Long fromId = body.get("fromNodeId") instanceof Number ? ((Number) body.get("fromNodeId")).longValue() : null;
            Long toId = body.get("toNodeId") instanceof Number ? ((Number) body.get("toNodeId")).longValue() : null;
            Long routingPathId = body.get("routingPathId") instanceof Number ? ((Number) body.get("routingPathId")).longValue() : null;
            boolean simulateBreak = Boolean.TRUE.equals(body.get("simulateBreak"));
            return ResponseEntity.accepted().body(diagnosticQueueService.enqueueTrace(fromId, toId, routingPathId, simulateBreak));
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/diagnostics/{linkId}")
    public ResponseEntity<?> enqueueDiagnostic(@PathVariable Long linkId) {
        try {
            return ResponseEntity.accepted().body(diagnosticQueueService.enqueueForLink(linkId));
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/monitor/toggle")
    public Map<String, Object> toggleSimulation(@RequestBody Map<String, Object> body) {
        boolean enabled = Boolean.TRUE.equals(body.get("enabled"));
        scheduler.setAutoSimulation(enabled);
        return Map.of("ok", true, "autoSimulation", scheduler.isAutoSimulationEnabled());
    }

    @PostMapping("/monitor/simulate-fault")
    public Map<String, Object> simulateFault() {
        return scheduler.triggerRandomFault();
    }

    @PostMapping("/monitor/recover-all")
    public Map<String, Object> recoverAll() {
        return scheduler.recoverAll();
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        return sseRegistry.register();
    }

    @GetMapping("/reports/excel")
    public void downloadExcel(HttpServletResponse response) throws IOException {
        String filename = "GeoPulse_네트워크관제리포트_" + LocalDate.now() + ".xlsx";
        String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replaceAll("\\+", "%20");
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                "attachment; filename=\"geopulse-report.xlsx\"; filename*=UTF-8''" + encoded);
        networkService.exportExcelReport(response.getOutputStream());
    }
}
