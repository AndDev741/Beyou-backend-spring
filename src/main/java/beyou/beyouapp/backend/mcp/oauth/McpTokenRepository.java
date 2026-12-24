package beyou.beyouapp.backend.mcp.oauth;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface McpTokenRepository extends JpaRepository<McpToken, UUID> {

    /** Locked: two requests trading the same code or refresh token take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM McpToken t WHERE t.kind = :kind AND t.tokenHash = :hash")
    Optional<McpToken> lockByHash(McpToken.Kind kind, String hash);

    @Query("SELECT t FROM McpToken t JOIN FETCH t.grant g JOIN FETCH g.client WHERE t.tokenHash = :hash")
    Optional<McpToken> findWithGrant(String hash);

    /** Retired refresh tokens are kept a while longer, so that reuse can be told from a typo. */
    @Modifying
    @Query("DELETE FROM McpToken t WHERE t.expiresAt < :now AND (t.superseded = false OR t.expiresAt < :retiredBefore)")
    int deleteExpired(Instant now, Instant retiredBefore);
}
