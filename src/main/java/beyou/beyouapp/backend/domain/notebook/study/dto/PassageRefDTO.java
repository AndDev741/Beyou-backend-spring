package beyou.beyouapp.backend.domain.notebook.study.dto;

import java.util.UUID;

/** The book passage a question was asked about, as the chat history shows it. */
public record PassageRefDTO(UUID sourceId, String sourceTitle, int pageNumber, String text) {
}
