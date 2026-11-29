package beyou.beyouapp.backend.domain.notebook.book;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** A search hit shows the words it was found for, not the start of a 1600-character chunk. */
class BookSearchExcerptTest {

    @Test
    void aShortChunkIsShownWhole() {
        assertThat(NotebookBookService.excerpt("Slow  start\ndoubles the window.", "window"))
                .isEqualTo("Slow start doubles the window.");
    }

    @Test
    void aLongChunkIsCutAroundTheFirstWordFound() {
        String chunk = "a ".repeat(400) + "the congestion window halves " + "b ".repeat(400);

        String excerpt = NotebookBookService.excerpt(chunk, "Congestion window");

        assertThat(excerpt).contains("congestion window halves").startsWith("…").endsWith("…");
        assertThat(excerpt.length()).isLessThanOrEqualTo(NotebookBookService.EXCERPT_CHARS + 2);
    }

    @Test
    void noWordFoundShowsTheStart() {
        String chunk = "Start here. " + "x ".repeat(400);

        assertThat(NotebookBookService.excerpt(chunk, "absent")).startsWith("Start here.").endsWith("…");
    }
}
