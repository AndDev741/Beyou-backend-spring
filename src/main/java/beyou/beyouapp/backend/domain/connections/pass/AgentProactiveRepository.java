package beyou.beyouapp.backend.domain.connections.pass;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AgentProactiveRepository extends JpaRepository<AgentProactive, UUID> {

    /** Every account that asked for the pass. Read once an hour by the scheduler. */
    List<AgentProactive> findByEnabledTrue();

    /** When the Google account is disconnected the pass has nothing to read, so it goes off with it. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update AgentProactive p set p.enabled = false, p.updatedAt = :now where p.userId = :userId")
    int switchOff(@Param("userId") UUID userId, @Param("now") Instant now);
}
