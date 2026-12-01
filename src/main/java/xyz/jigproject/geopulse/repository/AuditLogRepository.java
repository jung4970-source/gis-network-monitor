package xyz.jigproject.geopulse.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.jigproject.geopulse.domain.AuditLog;

import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findTop100ByOrderByIdDesc();
    List<AuditLog> findTop50ByTargetTypeAndTargetIdOrderByIdDesc(String targetType, Long targetId);
}
