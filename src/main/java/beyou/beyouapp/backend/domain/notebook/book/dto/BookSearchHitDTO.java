package beyou.beyouapp.backend.domain.notebook.book.dto;

import java.util.UUID;

/** One place a search in a book found the words: the chunk, its page and a short excerpt around the match. */
public record BookSearchHitDTO(UUID chunkId, Integer pageNumber, String excerpt) {
}
