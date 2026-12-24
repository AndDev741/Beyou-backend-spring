package beyou.beyouapp.backend.domain.notebook.book;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceRepository;
import beyou.beyouapp.backend.exceptions.BusinessException;
import beyou.beyouapp.backend.exceptions.ErrorKey;
import lombok.RequiredArgsConstructor;

/**
 * The checks every book upload goes through, for a new PDF source and for the file of an old one.
 *
 * <p>The upload is copied to disk as it arrives ({@link BookFileStore#writeTemp}) and never read
 * into a {@code byte[]}: the multipart part is already on disk (Undertow spools it), the heap is
 * 384 MiB, and a book can be 60 MB.
 */
@Component
@RequiredArgsConstructor
public class BookUploads {

    /** Largest book. Links keep {@code LinkFetcher.MAX_PDF_BYTES} (15 MB): those are fetched into memory. */
    public static final long MAX_BOOK_BYTES = 60L * 1024 * 1024;

    /** Stored books per account, summed. */
    public static final long MAX_USER_BYTES = 1024L * 1024 * 1024;

    private final BookFileStore files;
    private final NotebookSourceRepository sourceRepository;

    /**
     * The upload as a temporary file, refused when it is empty, past {@link #MAX_BOOK_BYTES} or not
     * a PDF. The caller promotes it or discards it.
     */
    public BookFileStore.TempFile receive(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "No file was sent");
        }
        if (file.getSize() > MAX_BOOK_BYTES) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_TOO_LARGE, "The PDF must be under 60 MB");
        }
        BookFileStore.TempFile temp;
        try (InputStream in = file.getInputStream()) {
            temp = files.writeTemp(in);
        } catch (IOException unreadable) {
            throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The upload could not be read");
        }
        try {
            // The size the client declared is not the proof; what landed on disk is.
            if (temp.size() > MAX_BOOK_BYTES) {
                throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_TOO_LARGE, "The PDF must be under 60 MB");
            }
            // The magic number, not the client's content type: a browser will call anything a PDF.
            if (!startsWithPdfMagic(temp)) {
                throw new BusinessException(ErrorKey.NOTEBOOK_SOURCE_UNREADABLE, "The file is not a PDF");
            }
            return temp;
        } catch (RuntimeException refused) {
            files.discard(temp);
            throw refused;
        }
    }

    /**
     * Refuses a book that would take the account past {@link #MAX_USER_BYTES}.
     *
     * @param replacing bytes of a book this one replaces, which stop counting
     */
    public void checkQuota(UUID userId, long adding, long replacing) {
        long used = sourceRepository.sumFileSize(userId) - replacing;
        if (used + adding > MAX_USER_BYTES) {
            throw new BusinessException(ErrorKey.NOTEBOOK_BOOK_QUOTA_REACHED,
                    "Stored books are limited to 1 GB per account");
        }
    }

    private static boolean startsWithPdfMagic(BookFileStore.TempFile temp) {
        try (InputStream in = Files.newInputStream(temp.path())) {
            byte[] head = in.readNBytes(5);
            return head.length == 5 && new String(head, StandardCharsets.US_ASCII).equals("%PDF-");
        } catch (IOException unreadable) {
            return false;
        }
    }
}
