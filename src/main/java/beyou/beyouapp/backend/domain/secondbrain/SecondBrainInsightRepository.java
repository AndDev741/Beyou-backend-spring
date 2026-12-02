package beyou.beyouapp.backend.domain.secondbrain;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface SecondBrainInsightRepository extends JpaRepository<SecondBrainInsight, UUID> {

    /**
     * Replaces the account's overview, creating the row the first time. One statement, for the
     * reason given on {@link SecondBrainSourceSettingRepository#upsert}: two refreshes of an
     * account with no row must not end in a primary-key violation.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            INSERT INTO second_brain_insights (user_id, text, verdict, generated_at)
            VALUES (:userId, :text, :verdict, :generatedAt)
            ON CONFLICT (user_id) DO UPDATE
                SET text = EXCLUDED.text,
                    verdict = EXCLUDED.verdict,
                    generated_at = EXCLUDED.generated_at
            """, nativeQuery = true)
    void upsert(@Param("userId") UUID userId,
                @Param("text") String text,
                @Param("verdict") String verdict,
                @Param("generatedAt") Instant generatedAt);

    /**
     * Replaces the account's overview only when it has one, and answers how many rows changed.
     * For a refresh that started while an overview existed: if the row is gone by the time the
     * model answers, the person turned the AI side off meanwhile, and the write must not bring
     * it back.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE second_brain_insights
               SET text = :text, verdict = :verdict, generated_at = :generatedAt
             WHERE user_id = :userId
            """, nativeQuery = true)
    int rewrite(@Param("userId") UUID userId,
                @Param("text") String text,
                @Param("verdict") String verdict,
                @Param("generatedAt") Instant generatedAt);

    /**
     * Deletes the account's overview. A statement rather than {@code deleteById}, so an account
     * with no overview is a statement that matched nothing and not a load of a missing row.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from SecondBrainInsight i where i.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
