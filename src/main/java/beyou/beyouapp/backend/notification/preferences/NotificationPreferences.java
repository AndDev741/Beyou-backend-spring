package beyou.beyouapp.backend.notification.preferences;

import java.time.Instant;
import java.time.LocalTime;
import java.util.UUID;

import beyou.beyouapp.backend.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * Whether this account may be sent engagement mail, and the token that turns it off
 * from inside a message. Since V40, also how calendar reminders reach it, and since V49
 * whether Second Brain may mail it.
 *
 * <p>One row per user, keyed by the user's own id — see {@code V24} for why this is a
 * table of its own rather than two columns on {@link User}, and why the token is stored
 * raw where every other token in this codebase is hashed.
 *
 * <p><b>Absence means the default.</b> No row is written until something needs one, so
 * every reader has to treat a missing row as "opted in, no token yet" rather than as
 * "opted out". {@link NotificationPreferencesService} is the only place that decision
 * lives; nothing else should query this repository directly. The one switch whose default
 * is off is {@link #secondBrainEmail}, and a missing row reads as off for it too.
 */
@Entity
@Table(name = "notification_preferences")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@ToString
public class NotificationPreferences {

    /**
     * The owning account's id, which is also this row's primary key. {@link MapsId}
     * derives it from {@link #user} so the two can never disagree — a surrogate id
     * beside a unique constraint would allow exactly that.
     */
    @Id
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    /**
     * LAZY, and it matters more here than it looks. This entity is reached from the
     * nightly nudge pass, which walks a page of accounts at a time; an EAGER
     * association would load the whole {@link User} graph per row to answer a question
     * about one boolean.
     */
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId
    @JoinColumn(name = "user_id")
    @ToString.Exclude
    private User user;

    @Column(name = "engagement_email", nullable = false)
    private boolean engagementEmail = true;

    /**
     * Calendar reminder mail, sent when a reminder got no reaction in the browser. Separate
     * from {@link #engagementEmail} on purpose: turning off nudges nobody asked for must not
     * silence a reminder somebody set themselves.
     */
    @Column(name = "reminder_email", nullable = false)
    private boolean reminderEmail = true;

    /**
     * Browser notifications for calendar reminders. The server stores the choice so it follows
     * the account across devices; the browser still has to grant the permission on each one.
     */
    @Column(name = "reminder_web", nullable = false)
    private boolean reminderWeb = true;

    /** The time an untimed calendar task reminds at. Must agree with the V40 column default. */
    @Column(name = "reminder_default_time", nullable = false)
    private LocalTime reminderDefaultTime = ReminderSettings.DEFAULTS.defaultTime();

    /**
     * Second Brain mail: the week's closing and a question when the person drifts. Off until
     * the person turns it on, the opposite of the switches above, because it is mail about
     * what Beyou concluded about them and not a reminder they set. Must agree with the V49
     * column default, and with what {@link NotificationPreferencesService#secondBrainEmail}
     * answers for an account with no row.
     */
    @Column(name = "second_brain_email", nullable = false)
    private boolean secondBrainEmail = false;

    /**
     * The unguessable value an unsubscribe link carries. Never logged, and never sent
     * to a client that did not already present it: it is a capability, so anything that
     * echoes it widens who can use it.
     */
    @Column(name = "unsubscribe_token", nullable = false, length = 64)
    @ToString.Exclude
    private String unsubscribeToken;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
