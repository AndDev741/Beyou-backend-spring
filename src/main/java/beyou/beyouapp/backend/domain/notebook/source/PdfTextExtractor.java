package beyou.beyouapp.backend.domain.notebook.source;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;

/**
 * The text of a PDF, page by page.
 *
 * <p>Page by page because a citation names a page ("CLRS p. 296"), so every chunk has to know
 * where it came from.
 *
 * <p>Two ways in. A PDF a link pointed at (15 MB at most, see {@code LinkFetcher}) is read from
 * memory, and only its text survives. A book stored for the reader is read from its file on disk
 * with PDFBox's temp-file stream cache, so a 60 MB book is never assembled in a heap of 384 MiB;
 * that read can also start part way, which is how an old source whose reading stopped at page 800
 * gets the rest of its pages without its first 800 being chunked again.
 *
 * <p>A PDF that yields no text at all is refused as unreadable. That is nearly always a scan
 * with no text layer, and a source that answers every question with nothing is worse than an
 * error the person can act on.
 */
@Component
public class PdfTextExtractor {

    /**
     * Pages read from one file. Past this, the rest of the book is left out. 2000 covers every
     * textbook seen so far (CLRS is about 1300); it was 800 until the reader, and Systems
     * Performance (929 pages) lost its last 129.
     */
    static final int MAX_PAGES = 2000;

    /**
     * @param onPage called with each page number read, for the progress bar
     */
    public Extracted extract(byte[] bytes, IntConsumer onPage) {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            return read(document, 1, onPage);
        } catch (InvalidPasswordException locked) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The PDF is password protected");
        } catch (IOException broken) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The PDF could not be read");
        }
    }

    /**
     * Reads a stored book from disk, from {@code fromPage} on (1-based). A start past the last
     * page reads nothing and still reports the page count. Only a read from page 1 is refused
     * for having no text: later pages of a book can be blank.
     */
    public Extracted extract(Path file, int fromPage, IntConsumer onPage) {
        try (PDDocument document = open(file)) {
            return read(document, Math.max(1, fromPage), onPage);
        } catch (InvalidPasswordException locked) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The PDF is password protected");
        } catch (IOException broken) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The PDF could not be read");
        }
    }

    /** The number of pages of a PDF on disk, refusing one that does not open. */
    public int pageCount(Path file) {
        try (PDDocument document = open(file)) {
            return document.getNumberOfPages();
        } catch (InvalidPasswordException locked) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The PDF is password protected");
        } catch (IOException broken) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The PDF could not be read");
        }
    }

    private static PDDocument open(Path file) throws IOException {
        return Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache());
    }

    private static Extracted read(PDDocument document, int fromPage, IntConsumer onPage) throws IOException {
        int last = Math.min(document.getNumberOfPages(), MAX_PAGES);
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setSortByPosition(true);
        List<TextChunker.PageText> texts = new ArrayList<>();
        int chars = 0;
        for (int page = fromPage; page <= last; page++) {
            stripper.setStartPage(page);
            stripper.setEndPage(page);
            String text = stripper.getText(document);
            chars += text.strip().length();
            texts.add(new TextChunker.PageText(page, text));
            onPage.accept(page);
        }
        if (fromPage == 1 && chars == 0) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The PDF has no text layer");
        }
        return new Extracted(texts, document.getNumberOfPages());
    }

    public record Extracted(List<TextChunker.PageText> pages, int pageCount) {
    }
}
