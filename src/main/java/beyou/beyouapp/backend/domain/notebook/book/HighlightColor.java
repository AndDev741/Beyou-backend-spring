package beyou.beyouapp.backend.domain.notebook.book;

/**
 * The four highlight colours. Mirrored by {@code notebook_book_highlights_color_check} in V48:
 * a value added here and not there fails every write of it. The clients draw them from theme
 * tokens ({@code --book-hl-yellow} and so on), never from a hex.
 */
public enum HighlightColor {
    YELLOW,
    GREEN,
    BLUE,
    PINK
}
