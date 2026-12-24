package beyou.beyouapp.backend.unit.book;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.notebook.book.HighlightColor;
import beyou.beyouapp.backend.domain.notebook.book.dto.HighlightDTO;
import beyou.beyouapp.backend.domain.notebook.book.dto.RectDTO;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceKind;
import beyou.beyouapp.backend.domain.notebook.source.NotebookSourceStatus;
import beyou.beyouapp.backend.domain.notebook.source.dto.SourceDTO;
import beyou.beyouapp.backend.domain.notebook.study.dto.ChatMessageDTO;
import beyou.beyouapp.backend.domain.notebook.study.dto.PassageRefDTO;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The names the web and mobile clients code against. A boolean record component called
 * {@code hasFile} must reach the wire as {@code hasFile}, not {@code file}.
 */
class BookDtoJsonTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void theSourceCarriesTheBookFields() {
        SourceDTO source = new SourceDTO(UUID.randomUUID(), UUID.randomUUID(), "Networks", false, NotebookSourceKind.PDF,
                "tcp.pdf", null, NotebookSourceStatus.READY, 100, null, true, 590, 1000, Instant.now(),
                true, 1234L, "ab".repeat(32), 214);

        JsonNode json = mapper.readTree(mapper.writeValueAsString(source));

        assertThat(json.get("hasFile").asBoolean()).isTrue();
        assertThat(json.get("fileSize").asLong()).isEqualTo(1234L);
        assertThat(json.get("fileSha256").asString()).hasSize(64);
        assertThat(json.get("readingPage").asInt()).isEqualTo(214);
    }

    @Test
    void aHighlightAndAChatPassageKeepTheirNames() {
        HighlightDTO highlight = new HighlightDTO(UUID.randomUUID(), UUID.randomUUID(), 3,
                List.of(new RectDTO(0.1, 0.2, 0.3, 0.04)), "quote", null, null, HighlightColor.BLUE, null,
                Instant.now(), Instant.now());
        ChatMessageDTO message = new ChatMessageDTO(UUID.randomUUID(), "USER", "Explain", List.of(), Instant.now(), null,
                new PassageRefDTO(UUID.randomUUID(), "tcp.pdf", 20, "Fast retransmit"));

        JsonNode h = mapper.readTree(mapper.writeValueAsString(highlight));
        JsonNode m = mapper.readTree(mapper.writeValueAsString(message));

        assertThat(h.get("rects").get(0).get("w").asDouble()).isEqualTo(0.3);
        assertThat(h.get("color").asString()).isEqualTo("BLUE");
        assertThat(h.has("note")).isTrue();
        assertThat(m.get("passage").get("sourceTitle").asString()).isEqualTo("tcp.pdf");
        assertThat(m.get("passage").get("pageNumber").asInt()).isEqualTo(20);
    }
}
