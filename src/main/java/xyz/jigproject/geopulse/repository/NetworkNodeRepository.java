package xyz.jigproject.geopulse.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import xyz.jigproject.geopulse.domain.NetworkNode;

import java.util.List;
import java.util.Optional;

public interface NetworkNodeRepository extends JpaRepository<NetworkNode, Long> {
    Optional<NetworkNode> findByCode(String code);
    List<NetworkNode> findAllByOrderByIdAsc();
}
