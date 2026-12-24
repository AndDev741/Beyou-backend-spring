package beyou.beyouapp.backend.domain.connections.notion;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;

/**
 * Every write after the first is a targeted update. The row is touched from three directions
 * (a trip starting, a trip ending, a token being renewed in the middle of a chat turn), and
 * saving a whole entity read a moment earlier would write the other two back to what they were.
 */
public interface NotionConnectionRepository extends JpaRepository<NotionConnection, UUID> {

    /** Writes the trip a person is leaving on, over any earlier one they did not finish. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update NotionConnection c set c.pendingClientId = :clientId, c.pendingStateHash = :stateHash, "
            + "c.pendingVerifierEnc = :verifierEnc, c.pendingLevel = :level, c.pendingExpiresAt = :expiresAt, "
            + "c.updatedAt = :now where c.userId = :userId")
    int startTrip(@Param("userId") UUID userId, @Param("clientId") String clientId,
            @Param("stateHash") String stateHash, @Param("verifierEnc") String verifierEnc,
            @Param("level") ConnectionLevel level, @Param("expiresAt") Instant expiresAt, @Param("now") Instant now);

    /**
     * The claim on a trip. Of two requests carrying the same state, one clears it and goes on;
     * the other gets zero.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update NotionConnection c set c.pendingClientId = null, c.pendingStateHash = null, "
            + "c.pendingVerifierEnc = null, c.pendingLevel = null, c.pendingExpiresAt = null "
            + "where c.userId = :userId and c.pendingStateHash = :stateHash")
    int spendTrip(@Param("userId") UUID userId, @Param("stateHash") String stateHash);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update NotionConnection c set c.clientId = :clientId, c.refreshTokenEnc = :refreshTokenEnc, "
            + "c.writeGranted = :writeGranted, c.workspaceName = :workspaceName, c.level = :level, "
            + "c.needsReconnect = false, c.connectedAt = :now, c.updatedAt = :now where c.userId = :userId")
    int connected(@Param("userId") UUID userId, @Param("clientId") String clientId,
            @Param("refreshTokenEnc") String refreshTokenEnc, @Param("writeGranted") boolean writeGranted,
            @Param("workspaceName") String workspaceName, @Param("level") ConnectionLevel level,
            @Param("now") Instant now);

    /**
     * Notion hands a new refresh token with every renewal and keeps the one traded in for a
     * short while only; one older than that, presented again, ends the whole connection.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update NotionConnection c set c.refreshTokenEnc = :refreshTokenEnc, c.updatedAt = :now "
            + "where c.userId = :userId and c.refreshTokenEnc is not null")
    int rotate(@Param("userId") UUID userId, @Param("refreshTokenEnc") String refreshTokenEnc,
            @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update NotionConnection c set c.level = :level, c.updatedAt = :now where c.userId = :userId")
    int setLevel(@Param("userId") UUID userId, @Param("level") ConnectionLevel level, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update NotionConnection c set c.needsReconnect = true, c.updatedAt = :now where c.userId = :userId")
    int markNeedsReconnect(@Param("userId") UUID userId, @Param("now") Instant now);
}
