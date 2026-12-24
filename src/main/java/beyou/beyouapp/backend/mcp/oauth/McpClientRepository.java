package beyou.beyouapp.backend.mcp.oauth;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface McpClientRepository extends JpaRepository<McpClient, UUID> {

    Optional<McpClient> findByClientId(String clientId);

    long countByApprovedAtIsNull();

    List<McpClient> findByApprovedAtIsNullOrderByCreatedAtAsc(Limit limit);

    @Modifying
    @Query("DELETE FROM McpClient c WHERE c.approvedAt IS NULL AND c.createdAt < :before")
    int deleteNeverApprovedBefore(Instant before);
}
