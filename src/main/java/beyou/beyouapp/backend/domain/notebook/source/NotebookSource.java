package beyou.beyouapp.backend.domain.notebook.source;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.DynamicUpdate;

import beyou.beyouapp.backend.user.User;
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
 * Something the study AI may quote: a PDF, a web page, or pasted text, attached to a page.
 *
 * <p>Attached to a page and seen from below it: a source on the topic is readable from every
 * node in it, and a source on a node only from that node and what is under it. The study room's
 * scope is the page plus its ancestors (see {@code NotebookSourceService.scopeOf}).
 *
 * <p>The text lives in {@code notebook_source_chunks}, written and read with JdbcTemplate (see
 * {@code SourceChunkStore}). Since V48 a PDF uploaded from the app also keeps its file, for the
 * book reader ({@code BookFileStore}); {@link #hasFile()} says whether this one does. PDFs added
 * before that, links and pasted text have none.
 */
@Entity
@Table(name = "notebook_sources")
// Ingestion writes status and progress from its pool thread while the person can switch the
// source on or off. Without this, a toggle that loaded the row mid-read would write the old
// status back over READY. Same reasoning as NotebookPage.
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@ToString
public class NotebookSource {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @ToString.Exclude
    private User user;

    @Column(name = "page_id", nullable = false)
    private UUID pageId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private NotebookSourceKind kind;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(length = 2048)
    private String url;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private NotebookSourceStatus status;

    @Column(nullable = false)
    private int progress;

    @Column(name = "error_key", length = 64)
    private String errorKey;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "page_count")
    private Integer pageCount;

    @Column(name = "char_count")
    private Integer charCount;

    /** Bytes of the stored file, or null when the source has none (see {@link #hasFile()}). */
    @Column(name = "file_size")
    private Long fileSize;

    @Column(name = "file_sha256", length = 64)
    private String fileSha256;

    /**
     * The page the person was last on in the reader, 1-based physical. Written only by the
     * targeted update in {@code NotebookSourceRepository.saveReadingPage}, never through the
     * entity, because ingestion writes this row from another thread.
     */
    @Column(name = "reading_page")
    private Integer readingPage;

    @Column(name = "reading_updated_at")
    private Instant readingUpdatedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** True when the source has a stored file the reader can open. */
    public boolean hasFile() {
        return fileSize != null;
    }
}
