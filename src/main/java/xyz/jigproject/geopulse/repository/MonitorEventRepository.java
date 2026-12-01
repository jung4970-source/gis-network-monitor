package xyz.jigproject.geopulse.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.jigproject.geopulse.domain.MonitorEvent;

import java.util.List;

public interface MonitorEventRepository extends JpaRepository<MonitorEvent, Long> {
    List<MonitorEvent> findTop60ByOrderByIdDesc();
}
