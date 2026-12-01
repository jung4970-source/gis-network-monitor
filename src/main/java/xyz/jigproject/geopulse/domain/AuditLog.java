package xyz.jigproject.geopulse.domain;

import javax.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "audit_logs")
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 20)
    private String action; // CREATE, UPDATE, DELETE

    @Column(name = "target_type", nullable = false, length = 20)
    private String targetType; // NODE, LINK

    @Column(name = "target_id")
    private Long targetId;

    @Column(name = "target_code", length = 40)
    private String targetCode;

    @Column(name = "target_name", length = 140)
    private String targetName;

    @Column(nullable = false, length = 60)
    private String actor = "관제 운영자";

    @Column(nullable = false, columnDefinition = "TEXT")
    private String summary;

    @Column(name = "changes_detail", columnDefinition = "TEXT")
    private String changesDetail;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public AuditLog() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }

    public String getTargetType() { return targetType; }
    public void setTargetType(String targetType) { this.targetType = targetType; }

    public Long getTargetId() { return targetId; }
    public void setTargetId(Long targetId) { this.targetId = targetId; }

    public String getTargetCode() { return targetCode; }
    public void setTargetCode(String targetCode) { this.targetCode = targetCode; }

    public String getTargetName() { return targetName; }
    public void setTargetName(String targetName) { this.targetName = targetName; }

    public String getActor() { return actor; }
    public void setActor(String actor) { this.actor = actor; }

    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }

    public String getChangesDetail() { return changesDetail; }
    public void setChangesDetail(String changesDetail) { this.changesDetail = changesDetail; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
