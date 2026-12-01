package xyz.jigproject.geopulse.domain;

import javax.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "routing_paths")
public class RoutingPath {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 40)
    private String code;

    @Column(nullable = false, length = 160)
    private String name;

    @Column(nullable = false, length = 20)
    private String protocol = "BGP";

    @Column(name = "service_type", nullable = false, length = 60)
    private String serviceType = "전국 백본";

    @Column(name = "source_node_id", nullable = false)
    private Long sourceNodeId;

    @Column(name = "target_node_id", nullable = false)
    private Long targetNodeId;

    @Column(name = "primary_hop_ids", nullable = false, columnDefinition = "TEXT")
    private String primaryHopIds;

    @Column(name = "backup_hop_ids", columnDefinition = "TEXT")
    private String backupHopIds;

    @Column(nullable = false)
    private Integer metric = 100;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public RoutingPath() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getProtocol() { return protocol; }
    public void setProtocol(String protocol) { this.protocol = protocol; }

    public String getServiceType() { return serviceType; }
    public void setServiceType(String serviceType) { this.serviceType = serviceType; }

    public Long getSourceNodeId() { return sourceNodeId; }
    public void setSourceNodeId(Long sourceNodeId) { this.sourceNodeId = sourceNodeId; }

    public Long getTargetNodeId() { return targetNodeId; }
    public void setTargetNodeId(Long targetNodeId) { this.targetNodeId = targetNodeId; }

    public String getPrimaryHopIds() { return primaryHopIds; }
    public void setPrimaryHopIds(String primaryHopIds) { this.primaryHopIds = primaryHopIds; }

    public String getBackupHopIds() { return backupHopIds; }
    public void setBackupHopIds(String backupHopIds) { this.backupHopIds = backupHopIds; }

    public Integer getMetric() { return metric; }
    public void setMetric(Integer metric) { this.metric = metric; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
