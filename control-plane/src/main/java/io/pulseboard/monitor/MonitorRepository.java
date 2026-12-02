package io.pulseboard.monitor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MonitorRepository extends JpaRepository<Monitor, UUID> {
    List<Monitor> findAllByOwnerId(String ownerId);
    List<Monitor> findAllByEnabledTrue();
    Optional<Monitor> findByIdAndOwnerId(UUID id, String ownerId);
}
