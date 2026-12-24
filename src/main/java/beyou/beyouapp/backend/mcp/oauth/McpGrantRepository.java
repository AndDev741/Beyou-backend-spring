package beyou.beyouapp.backend.mcp.oauth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface McpGrantRepository extends JpaRepository<McpGrant, UUID> {

    /** The apps that can still get in: the ones holding a token that has not run out. */
    @Query("SELECT g FROM McpGrant g JOIN FETCH g.client WHERE g.userId = :userId AND EXISTS "
            + "(SELECT 1 FROM McpToken t WHERE t.grant = g AND t.kind <> beyou.beyouapp.backend.mcp.oauth.McpToken.Kind.CODE "
            + "AND t.expiresAt > :now) ORDER BY g.createdAt DESC, g.id DESC")
    List<McpGrant> findLive(UUID userId, Instant now);

    /** The tokens go with the grant through the foreign key, in this and the deletes below. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM McpGrant g WHERE g.id = :id")
    int deleteGrant(UUID id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM McpGrant g WHERE g.id = :id AND g.userId = :userId")
    int deleteOwned(UUID id, UUID userId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM McpGrant g WHERE g.userId = :userId")
    int deleteAllForUser(UUID userId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM McpGrant g WHERE g.userId = :userId AND g.client.id = :clientId AND g.id <> :keep")
    int deleteOthers(UUID userId, UUID clientId, UUID keep);

    @Modifying
    @Query("DELETE FROM McpGrant g WHERE NOT EXISTS (SELECT 1 FROM McpToken t WHERE t.grant = g AND t.expiresAt > :now)")
    int deleteWithoutLiveToken(Instant now);

    /** Conditional, so a busy app costs one write a minute and not one per call. */
    @Modifying
    @Query("UPDATE McpGrant g SET g.lastUsedAt = :now WHERE g.id = :id AND (g.lastUsedAt IS NULL OR g.lastUsedAt < :stale)")
    int touch(UUID id, Instant now, Instant stale);
}
