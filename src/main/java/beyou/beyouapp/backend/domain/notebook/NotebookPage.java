package beyou.beyouapp.backend.domain.notebook;

import java.time.Instant;
import java.util.UUID;

import beyou.beyouapp.backend.domain.category.Category;
import beyou.beyouapp.backend.domain.goal.Goal;
import beyou.beyouapp.backend.domain.habit.Habit;
import beyou.beyouapp.backend.domain.notebook.study.StudyScope;
import beyou.beyouapp.backend.user.User;
import org.hibernate.annotations.DynamicUpdate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * One page of the study notebook. A topic is a page too: the root, with no parent.
 *
 * <p>{@code parentId} and {@code topicId} are plain ids rather than associations. Every read
 * of the tree loads a topic's pages in one query and assembles them in memory
 * ({@link NotebookPageService#tree}), so a lazy parent proxy would only be a way to trigger one query per
 * page by accident.
 *
 * <p>{@code content} is the BlockNote document as JSON, and {@code contentText} is the plain
 * text {@link BlockText} extracted from it on the server. The AI reads the second one, and it
 * is never taken from the client, because a client could send any text it liked as "what the
 * page says".
 *
 * <p>{@code status} is written only by {@link NotebookProgressService}. See there for why it is
 * stored rather than computed on every read.
 *
 * <p>{@code @DynamicUpdate} because a page row has writers that load it at different moments.
 * Finishing a node below moves this page's status, and a full-row UPDATE from that request
 * writes back every column as it was loaded. If the autosave committed in between, the old
 * document comes back. With only the changed columns in the UPDATE, each writer touches what
 * it changed. There is no {@code @Version} anywhere in the model, and the autosave should not
 * start failing because a status moved underneath it.
 *
 * <p>The document itself is the one exception: {@code contentRevision} goes up on every write
 * of it, and every writer writes through {@link NotebookPageRepository#writeContentIfAt}, a
 * compare-and-set on that number (V37). Two editors on one page then cannot overwrite each
 * other; the one that saved from an older revision is told so and merges.
 */
@Entity
@Table(name = "notebook_pages")
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@ToString
public class NotebookPage {

    public static final int MAX_TITLE_LENGTH = 255;
    /**
     * Also the limit of a roadmap draft's "why", which becomes the description when the topic is
     * created. Keep the two on this constant, or a draft can be written that cannot be created.
     */
    public static final int MAX_DESCRIPTION_LENGTH = 600;
    public static final int MAX_ICON_LENGTH = 64;
    public static final int MAX_STUDY_GOAL_LENGTH = 300;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @ToString.Exclude
    private User user;

    @Column(name = "parent_id")
    private UUID parentId;

    @Column(name = "topic_id")
    private UUID topicId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private NotebookPageKind kind;

    @Column(nullable = false, length = MAX_TITLE_LENGTH)
    private String title;

    @Column(length = MAX_ICON_LENGTH)
    private String icon;

    @Column(length = MAX_DESCRIPTION_LENGTH)
    private String description;

    @Column(columnDefinition = "text")
    @ToString.Exclude
    private String content;

    @Column(name = "content_text", columnDefinition = "text")
    @ToString.Exclude
    private String contentText;

    /** Goes up on every write of {@code content}. See the class comment. */
    @Column(name = "content_revision", nullable = false)
    private long contentRevision;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private NotebookStatus status = NotebookStatus.TO_STUDY;

    @Column(name = "status_manual", nullable = false)
    private boolean statusManual;

    @Column(nullable = false)
    private int position;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "goal_id")
    @ToString.Exclude
    private Goal goal;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id")
    @ToString.Exclude
    private Category category;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "habit_id")
    @ToString.Exclude
    private Habit habit;

    @Column(name = "done_xp_at")
    private Instant doneXpAt;

    @Column(name = "last_opened_at")
    private Instant lastOpenedAt;

    /**
     * When the topic was archived, or null while it is in use. Only a topic is ever stamped; a
     * page counts as archived when its topic is. See V54 and NotebookPageService.setArchived.
     */
    @Column(name = "archived_at")
    private Instant archivedAt;

    /** The study room's goal for this page, sent with every answer. See V36. */
    @Column(name = "study_goal", length = MAX_STUDY_GOAL_LENGTH)
    private String studyGoal;

    @Enumerated(EnumType.STRING)
    @Column(name = "study_scope", nullable = false, length = 16)
    private StudyScope studyScope = StudyScope.PAGE;

    /** When the study room was last set up; null opens the room on its setup screen. */
    @Column(name = "study_setup_at")
    private Instant studySetupAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** A topic: the root of its own tree. */
    public static NotebookPage topic(User user, String title, Instant now) {
        NotebookPage page = new NotebookPage();
        page.user = user;
        page.kind = NotebookPageKind.TOPIC;
        page.title = title;
        page.createdAt = now;
        page.updatedAt = now;
        return page;
    }

    /** A page under {@code parent}, in the parent's topic. */
    public static NotebookPage childOf(NotebookPage parent, String title, Instant now) {
        NotebookPage page = new NotebookPage();
        page.user = parent.getUser();
        page.kind = NotebookPageKind.PAGE;
        page.parentId = parent.getId();
        page.topicId = parent.rootId();
        page.title = title;
        page.createdAt = now;
        page.updatedAt = now;
        return page;
    }

    /** The topic this page belongs to: itself when it is one. */
    public UUID rootId() {
        return kind == NotebookPageKind.TOPIC ? id : topicId;
    }

    public boolean isTopic() {
        return kind == NotebookPageKind.TOPIC;
    }

    /** True for an archived topic. A page inside one answers false: ask its topic. */
    public boolean archived() {
        return archivedAt != null;
    }
}
