package beyou.beyouapp.backend.domain.notebook.book.dto;

import java.time.Instant;

/**
 * Where the reader loads the book from. {@code url} is relative to the API's origin
 * ({@code /api/v1/notebook/book-files/{id}?exp=...&sig=...}): the client puts its API host in front.
 */
public record BookFileUrlDTO(String url, Instant expiresAt) {
}
