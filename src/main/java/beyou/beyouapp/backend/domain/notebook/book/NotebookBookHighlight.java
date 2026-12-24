package beyou.beyouapp.backend.domain.notebook.book;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/**
 * A marked passage of a book: the page, where on it, the words, a colour and an optional note.
 *
 * <p>The page is the physical one, 1-based, the same numbering PDFBox gives the chunks, so a
 * highlight and the AI's passage from that page agree without conversion. The rectangles are
 * relative to the page box (each value 0..1), so they land on the same words at any zoom and on
 * any screen. The quote with a little text either side is what the AI reads and what finds the
 * passage again if the rendering ever shifts.
 */
@Entity
@Table(name = "notebook_book_highlights")
@Getter
@Setter
@NoArgsConstructor
@ToString
public class NotebookBookHighlight {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "source_id", nullable = false, updatable = false)
    private UUID sourceId;

    @Column(name = "page_number", nullable = false, updatable = false)
    private int pageNumber;

    /** JSON [{x,y,w,h}]. */
    @Column(nullable = false, updatable = false, columnDefinition = "text")
    @ToString.Exclude
    private String rects;

    @Column(nullable = false, updatable = false, length = 4000)
    @ToString.Exclude
    private String quote;

    @Column(updatable = false, length = 200)
    @ToString.Exclude
    private String prefix;

    @Column(updatable = false, length = 200)
    @ToString.Exclude
    private String suffix;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private HighlightColor color;

    @Column(length = 4000)
    @ToString.Exclude
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
