package xyz.jigproject.geopulse.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.jigproject.geopulse.domain.RoutingPath;

import java.util.List;

public interface RoutingPathRepository extends JpaRepository<RoutingPath, Long> {
    List<RoutingPath> findAllByOrderByIdAsc();
}
