package beyou.beyouapp.backend.controllers;

import java.util.List;
import java.util.UUID;

import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import beyou.beyouapp.backend.domain.notebook.book.BookHighlightService;
import beyou.beyouapp.backend.domain.notebook.book.NotebookBookService;
import beyou.beyouapp.backend.domain.notebook.book.dto.BookFileUrlDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.BookSearchHitDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.CreateHighlightRequestDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.HighlightDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.ReadingRequestDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.UpdateHighlightRequestDTO;
import beyou.beyouapp.backend.domain.notebook.source.dto.SourceDTO;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * Study notebook: the book reader. A book is a PDF source with a stored file.
 *
 * <p>{@code GET /notebook/book-files/{id}} is the one route here with no session. pdf.js loads the
 * book from it with byte ranges over a long read, and it cannot carry or renew a JWT, so the URL
 * carries an HMAC instead ({@code BookUrlSigner}); it is listed in BOTH SecurityFilter's bypass and
 * SecurityConfig's permitAll, GET and HEAD only, has a per-address rate bucket of its own, and a CORS
 * entry of its own that takes any origin without credentials (the phone's WebView reader is file://).
 */
@RestController
@RequestMapping("/notebook")
@RequiredArgsConstructor
public class NotebookBookController {

    private final NotebookBookService bookService;
    private final BookHighlightService highlightService;
    private final AuthenticatedUser authenticatedUser;

    /** The file of a PDF source that has none (an old one), or a replacement; then it is completed. */
    @PostMapping(value = "/sources/{sourceId}/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<SourceDTO> attach(@PathVariable UUID sourceId, @RequestParam("file") MultipartFile file) {
        return ResponseEntity.ok(bookService.attach(authenticatedUser.getAuthenticatedUser(), sourceId, file));
    }

    /** Runs the complete job again on a book with a stored file. */
    @PostMapping("/sources/{sourceId}/complete")
    public ResponseEntity<SourceDTO> complete(@PathVariable UUID sourceId) {
        return ResponseEntity.ok(bookService.complete(authenticatedUser.getAuthenticatedUser(), sourceId));
    }

    @GetMapping("/sources/{sourceId}/file-url")
    public ResponseEntity<BookFileUrlDTO> fileUrl(@PathVariable UUID sourceId) {
        return ResponseEntity.ok(bookService.fileUrl(authenticatedUser.getAuthenticatedUser(), sourceId));
    }

    /**
     * The book itself, behind a signed link. A {@code Resource} body makes Spring answer a Range
     * request with 206 and only those bytes, which is what lets pdf.js show page 1 of a 60 MB book
     * without fetching the rest. Private cache only: the URL is a capability, and a shared cache
     * holding the bytes would hand them out after the signature expired.
     */
    @GetMapping("/book-files/{sourceId}")
    public ResponseEntity<Resource> file(@PathVariable UUID sourceId,
            @RequestParam(name = "exp", required = false) String exp,
            @RequestParam(name = "sig", required = false) String sig) {
        Resource book = bookService.file(sourceId, exp, sig);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().build().toString())
                .body(book);
    }

    @PutMapping("/sources/{sourceId}/reading")
    public ResponseEntity<Void> saveReading(@PathVariable UUID sourceId, @Valid @RequestBody ReadingRequestDTO request) {
        bookService.saveReading(authenticatedUser.getAuthenticatedUser(), sourceId, request.page());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/sources/{sourceId}/search")
    public ResponseEntity<List<BookSearchHitDTO>> search(@PathVariable UUID sourceId, @RequestParam("q") String q) {
        return ResponseEntity.ok(bookService.search(authenticatedUser.getAuthenticatedUser(), sourceId, q));
    }

    @GetMapping("/sources/{sourceId}/highlights")
    public ResponseEntity<List<HighlightDTO>> highlights(@PathVariable UUID sourceId) {
        return ResponseEntity.ok(highlightService.list(authenticatedUser.getAuthenticatedUser(), sourceId));
    }

    @PostMapping("/sources/{sourceId}/highlights")
    public ResponseEntity<HighlightDTO> createHighlight(@PathVariable UUID sourceId,
            @Valid @RequestBody CreateHighlightRequestDTO request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(highlightService.create(authenticatedUser.getAuthenticatedUser(), sourceId, request));
    }

    @PatchMapping("/highlights/{highlightId}")
    public ResponseEntity<HighlightDTO> updateHighlight(@PathVariable UUID highlightId,
            @Valid @RequestBody UpdateHighlightRequestDTO request) {
        return ResponseEntity.ok(highlightService.update(authenticatedUser.getAuthenticatedUser(), highlightId, request));
    }

    @DeleteMapping("/highlights/{highlightId}")
    public ResponseEntity<Void> deleteHighlight(@PathVariable UUID highlightId) {
        highlightService.delete(authenticatedUser.getAuthenticatedUser(), highlightId);
        return ResponseEntity.noContent().build();
    }
}
