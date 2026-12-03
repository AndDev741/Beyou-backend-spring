package beyou.beyouapp.backend.domain.secondbrain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * One week's closing for one account: the week in numbers as it stood when the review was
 * written, the model's paragraph over them, and what the person said they want from the week
 * after.
 *
 * <p>{@link #userId} is a bare id, like {@link SecondBrainFact#getUserId()}; the foreign key,
 * its cascade and the unique key on {@code (user_id, week_start)} live in V49. Rows are written
 * by {@link SecondBrainReviews} and by nothing else.
 */
@Entity
@Getter
@Setter
@NoArgsConstructor
@ToString
@Table(
    name = "second_brain_weekly_reviews",
    uniqueConstraints = @UniqueConstraint(
            name = "second_brain_weekly_reviews_user_week_key", columnNames = {"user_id", "week_start"})
)
public class SecondBrainWeeklyReview {

    /** Mirrors the varchar(700) in V49. The model's paragraph is cut at a sentence to fit. */
    public static final int TEXT_MAX = 700;
    /** Mirrors the varchar(200) in V49. */
    public static final int INTENTION_MAX = 200;
    /** Reviews kept per account: a year of weeks. The oldest goes when a new one is written. */
    public static final int MAX_PER_USER = 52;

    /** Assigned by {@link SecondBrainReviews}: the insert is native, so nothing generates it. */
    @Id
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    /** The Monday, on the account's own calendar. */
    @Column(name = "week_start", nullable = false, updatable = false)
    private LocalDate weekStart;

    /** {@link SecondBrainReviewFacts} as JSON. Written once and never changed afterwards. */
    @Column(columnDefinition = "text", nullable = false, updatable = false)
    @ToString.Exclude
    private String facts;

    /** Null until the model wrote it, and for good when the AI side was never in use. */
    @Column(length = TEXT_MAX)
    @ToString.Exclude
    private String text;

    @Column(length = INTENTION_MAX)
    @ToString.Exclude
    private String intention;

    @Column(name = "seen_at")
    private Instant seenAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
