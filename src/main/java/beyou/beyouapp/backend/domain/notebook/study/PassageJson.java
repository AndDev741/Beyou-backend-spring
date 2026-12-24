package beyou.beyouapp.backend.domain.notebook.study;

import java.util.Optional;

import beyou.beyouapp.backend.domain.notebook.study.dto.PassageRefDTO;
import tools.jackson.databind.json.JsonMapper;

/**
 * A chat question's book passage as the JSON stored in {@code notebook_chat_messages.passage} and
 * back. Static like {@code DiagramJson}, so the export can read it without the service.
 */
public final class PassageJson {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private PassageJson() {}

    public static String write(PassageRefDTO passage) {
        return passage == null ? null : MAPPER.writeValueAsString(passage);
    }

    /** The stored passage, or empty when there is none or it does not parse. */
    public static Optional<PassageRefDTO> read(String json) {
        if (json == null || json.isBlank()) return Optional.empty();
        try {
            return Optional.of(MAPPER.readValue(json, PassageRefDTO.class));
        } catch (RuntimeException unreadable) {
            return Optional.empty();
        }
    }
}
