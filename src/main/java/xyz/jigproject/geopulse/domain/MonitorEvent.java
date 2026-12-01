package xyz.jigproject.geopulse.domain;

import javax.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "monitor_events")
public class MonitorEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_type", nullable = false, length = 30)
    private String eventType;

    @Column(nullable = false, length = 20)
    private String severity;

    @Column(name = "node_id")
    private Long nodeId;

    @Column(name = "node_name", length = 120)
    private String nodeName;

    @Column(name = "link_id")
    private Long linkId;

    @Column(name = "link_name", length = 140)
    private String linkName;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String message;

    @Column(name = "affected_summary", length = 300)
    private String affectedSummary;

    @Column(name = "fault_lng")
    private Double faultLng;

    @Column(name = "fault_lat")
    private Double faultLat;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public MonitorEvent() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getEventType() { return eventType; }
    public void setEventType(String eventType) { this.eventType = eventType; }

    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }

    public Long getNodeId() { return nodeId; }
    public void setNodeId(Long nodeId) { this.nodeId = nodeId; }

    public String getNodeName() { return nodeName; }
    public void setNodeName(String nodeName) { this.nodeName = nodeName; }

    public Long getLinkId() { return linkId; }
    public void setLinkId(Long linkId) { this.linkId = linkId; }

    public String getLinkName() { return linkName; }
    public void setLinkName(String linkName) { this.linkName = linkName; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public String getAffectedSummary() { return affectedSummary; }
    public void setAffectedSummary(String affectedSummary) { this.affectedSummary = affectedSummary; }

    public Double getFaultLng() { return faultLng; }
    public void setFaultLng(Double faultLng) { this.faultLng = faultLng; }

    public Double getFaultLat() { return faultLat; }
    public void setFaultLat(Double faultLat) { this.faultLat = faultLat; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
