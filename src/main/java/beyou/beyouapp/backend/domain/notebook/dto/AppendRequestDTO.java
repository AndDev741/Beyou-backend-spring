package beyou.beyouapp.backend.domain.notebook.dto;

import beyou.beyouapp.backend.domain.notebook.diagram.DiagramSpec;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

/**
 * What to add at the end of a page: markdown as blocks, a diagram as one diagram block, a book
 * quote as one bookQuote block, or several (markdown, then the diagram, then the quote). "Save to
 * page" from the study room and the assistant, and "To notes" from the book reader. At least one
 * must carry something, and a diagram must survive DiagramSanitizer; the service refuses either
 * with INVALID_REQUEST. A quote's source must be one of the person's, read from that page.
 */
public record AppendRequestDTO(@Size(max = 20_000) String markdown, DiagramSpec diagram, @Valid BookQuoteDTO bookQuote) {
}
