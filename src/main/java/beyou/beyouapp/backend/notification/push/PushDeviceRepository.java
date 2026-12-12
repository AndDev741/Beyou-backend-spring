package beyou.beyouapp.backend.notification.push;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface PushDeviceRepository extends JpaRepository<PushDevice, UUID> {

    /** Newest first, so the rows past the account's limit are at the end. */
    List<PushDevice> findByUserIdOrderByLastSeenAtDesc(UUID userId);

    /** Every account with a phone to reach. Read by the reminder, once per run. */
    @Query("select distinct d.userId from PushDevice d")
    List<UUID> findAccounts();

    /**
     * Stores a phone's token, or moves it. A token is unique, so the same phone signing in to
     * another account takes its row along and the first account can no longer reach it.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = "INSERT INTO push_devices (id, user_id, token, platform, created_at, last_seen_at) "
            + "VALUES (:id, :userId, :token, :platform, :now, :now) "
            + "ON CONFLICT (token) DO UPDATE SET user_id = EXCLUDED.user_id, platform = EXCLUDED.platform, "
            + "last_seen_at = EXCLUDED.last_seen_at", nativeQuery = true)
    int upsert(@Param("id") UUID id, @Param("userId") UUID userId, @Param("token") String token,
            @Param("platform") String platform, @Param("now") Instant now);

    /** A phone turning its own notifications off. Somebody else's token matches nothing. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("delete from PushDevice d where d.userId = :userId and d.token = :token")
    int forget(@Param("userId") UUID userId, @Param("token") String token);

    /** Firebase said this token is no longer valid. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("delete from PushDevice d where d.id = :id")
    int remove(@Param("id") UUID id);
}
