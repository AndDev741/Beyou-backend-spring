package beyou.beyouapp.backend.domain.notebook.dto;

import java.util.List;

/**
 * The notebook home in one call. {@code continueStudying} is null until a page has been opened.
 * {@code topics}, {@code continueStudying} and {@code review} leave archived topics out; those are
 * in {@code archived}, most recently archived first.
 */
public record HomeResponseDTO(List<TopicSummaryDTO> topics, ContinueDTO continueStudying, ReviewSummaryDTO review,
                              List<ArchivedTopicDTO> archived) {
}
