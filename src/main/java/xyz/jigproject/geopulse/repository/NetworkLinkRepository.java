package xyz.jigproject.geopulse.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.jigproject.geopulse.domain.NetworkLink;

import java.util.List;

public interface NetworkLinkRepository extends JpaRepository<NetworkLink, Long> {
    List<NetworkLink> findAllByOrderByIdAsc();
    List<NetworkLink> findBySourceNodeIdOrTargetNodeId(Long sourceNodeId, Long targetNodeId);
}
