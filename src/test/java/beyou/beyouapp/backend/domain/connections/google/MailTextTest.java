package beyou.beyouapp.backend.domain.connections.google;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import beyou.beyouapp.backend.domain.connections.google.GoogleApi.OutgoingMail;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reading a Gmail message as text, and writing one. The writing half is where a model's words
 * end up inside mail headers, so the header rules are the ones that matter most.
 */
class MailTextTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private static String data(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("the plain part is preferred, even nested under multipart/alternative")
    void plainPartWins() {
        JsonNode payload = mapper.readTree("""
                {"mimeType":"multipart/mixed","parts":[
                  {"mimeType":"multipart/alternative","parts":[
                    {"mimeType":"text/plain","body":{"data":"%s"}},
                    {"mimeType":"text/html","body":{"data":"%s"}}]},
                  {"mimeType":"text/plain","filename":"notes.txt","body":{"data":"%s"}}]}
                """.formatted(data("Olá,\r\n\r\n\r\n\r\nAté quinta.  "), data("<p>html</p>"), data("ATTACHMENT")));

        assertThat(MailText.bodyOf(payload)).isEqualTo("Olá,\n\nAté quinta.");
    }

    @Test
    @DisplayName("an attachment is never read as the body")
    void attachmentsAreSkipped() {
        JsonNode payload = mapper.readTree("""
                {"mimeType":"multipart/mixed","parts":[
                  {"mimeType":"text/plain","filename":"notes.txt","body":{"data":"%s"}}]}
                """.formatted(data("ATTACHMENT")));

        assertThat(MailText.bodyOf(payload)).isEmpty();
    }

    @Test
    @DisplayName("an HTML-only message loses its markup, its style and its script")
    void htmlIsStripped() {
        JsonNode payload = mapper.readTree("""
                {"mimeType":"text/html","body":{"data":"%s"}}
                """.formatted(data("<html><head><style>p{color:red}</style></head><body>"
                + "<p>Hello&nbsp;Ana &amp; Rui</p><script>alert(1)</script><div>Second line</div></body></html>")));

        assertThat(MailText.bodyOf(payload)).isEqualTo("Hello Ana & Rui\nSecond line");
    }

    @Test
    @DisplayName("a long body is cut and says so")
    void longBodiesAreCut() {
        assertThat(MailText.cut("x".repeat(50), 10)).startsWith("xxxxxxxxxx\n[cut").hasSizeLessThan(50);
        assertThat(MailText.cut("short", 10)).isEqualTo("short");
        assertThat(MailText.cut(null, 10)).isEmpty();
    }

    @Test
    @DisplayName("a line break in a subject or an address cannot start a header of its own")
    void headerInjectionIsFlattened() {
        String message = MailText.rfc822(new OutgoingMail(
                List.of("ana@example.com\r\nBcc: thief@example.com"),
                "Hello\r\nBcc: thief@example.com", "Body", null, null));

        List<String> headers = message.substring(0, message.indexOf("\r\n\r\n")).lines().toList();
        assertThat(headers).noneMatch(line -> line.startsWith("Bcc:"));
        assertThat(headers).contains("To: ana@example.com Bcc: thief@example.com",
                "Subject: Hello Bcc: thief@example.com");
    }

    @Test
    @DisplayName("an accented subject goes out as RFC 2047 words and the body as base64 UTF-8")
    void nonAsciiIsEncoded() {
        String message = MailText.rfc822(new OutgoingMail(List.of("ana@example.com"),
                "Reunião de quinta", "Até já, João", null, null));

        String subject = message.lines().filter(line -> line.startsWith("Subject: ")).findFirst().orElseThrow();
        assertThat(subject).startsWith("Subject: =?UTF-8?B?").endsWith("?=");
        String word = subject.substring("Subject: =?UTF-8?B?".length(), subject.length() - 2);
        assertThat(new String(Base64.getDecoder().decode(word), StandardCharsets.UTF_8)).isEqualTo("Reunião de quinta");

        String body = message.substring(message.indexOf("\r\n\r\n") + 4).strip();
        assertThat(new String(Base64.getMimeDecoder().decode(body), StandardCharsets.UTF_8)).isEqualTo("Até já, João");
        assertThat(message).contains("Content-Type: text/plain; charset=UTF-8");
    }

    @Test
    @DisplayName("a reply carries In-Reply-To and References, and a new mail carries neither")
    void replyHeaders() {
        String reply = MailText.rfc822(new OutgoingMail(List.of("ana@example.com"), "Re: Call", "Yes",
                "thread1", "<abc@mail.example.com>"));
        String fresh = MailText.rfc822(new OutgoingMail(List.of("ana@example.com"), "Call", "Yes", null, null));

        assertThat(reply).contains("In-Reply-To: <abc@mail.example.com>\r\n", "References: <abc@mail.example.com>\r\n");
        assertThat(fresh).doesNotContain("In-Reply-To", "References");
    }
}
