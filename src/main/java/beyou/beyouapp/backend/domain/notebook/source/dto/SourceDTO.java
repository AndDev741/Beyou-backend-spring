package beyou.beyouapp.backend.domain.notebook.source.dto;

import java.time.Instant;
import java.util.UUID;

import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceKind;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus;

/**
 * A source as the study room lists it.
 *
 * @param inherited   the source was added to a page above this one and is read from here too
 * @param errorKey    the ErrorKey name when the source FAILED, for the client to translate
 * @param hasFile     the source has a stored PDF the book reader can open
 * @param fileSize    bytes of the stored file, null without one
 * @param fileSha256  hex SHA-256 of the stored file, null without one. The clients key their
 *                    local copy of the book on it
 * @param readingPage the page the person was last on in the reader (1-based), null when never opened
 */
public record SourceDTO(
        UUID id,
        UUID pageId,
        String pageTitle,
        boolean inherited,
        NotebookSourceKind kind,
        String title,
        String url,
        NotebookSourceStatus status,
        int progress,
        String errorKey,
        boolean enabled,
        Integer pageCount,
        Integer charCount,
        Instant createdAt,
        boolean hasFile,
        Long fileSize,
        String fileSha256,
        Integer readingPage) {
}
