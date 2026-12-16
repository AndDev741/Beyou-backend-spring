package beyou.beyouapp.backend.domain.notebook.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * An archived topic as the home lists it: enough to open it or bring it back. {@code cardsDue}
 * counts its own pages' cards due today, which the general review no longer shows.
 */
public record ArchivedTopicDTO(UUID id, String title, String icon, ProgressDTO progress, int cardsDue,
                               Instant archivedAt) {
}
