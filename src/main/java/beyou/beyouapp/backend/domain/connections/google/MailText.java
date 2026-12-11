package beyou.beyouapp.backend.domain.connections.google;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

import beyou.beyouapp.backend.domain.connections.google.GoogleApi.OutgoingMail;
import tools.jackson.databind.JsonNode;

/**
 * The two directions a mail's text travels: out of Gmail's MIME tree into plain text the
 * assistant can read, and from a subject and a body into the RFC 822 message Gmail sends.
 */
final class MailText {

    private static final Pattern TAGS = Pattern.compile("<[^>]{0,2000}>");
    private static final Pattern DROPPED_BLOCKS =
            Pattern.compile("(?is)<(script|style|head)\\b.*?</\\1>");
    private static final Pattern BREAKS = Pattern.compile("(?i)<(br|/p|/div|/tr|/li|/h[1-6])\\b[^>]{0,200}>");
    private static final Pattern HEADER_BREAK = Pattern.compile("[\\r\\n]+");

    private MailText() {}

    /**
     * The message as plain text. The {@code text/plain} part when there is one, otherwise the
     * HTML with its markup taken out. Attachments are never read.
     */
    static String bodyOf(JsonNode payload) {
        String plain = find(payload, "text/plain", 0);
        if (plain != null && !plain.isBlank()) {
            return tidy(plain);
        }
        String html = find(payload, "text/html", 0);
        if (html != null && !html.isBlank()) {
            return tidy(stripHtml(html));
        }
        return "";
    }

    private static String find(JsonNode part, String mimeType, int depth) {
        if (depth > 8) {
            return null;
        }
        JsonNode filename = part.path("filename");
        boolean attachment = filename.isString() && !filename.asString().isBlank();
        if (!attachment && mimeType.equalsIgnoreCase(part.path("mimeType").asString(""))) {
            JsonNode data = part.path("body").path("data");
            if (data.isString() && !data.asString().isBlank()) {
                try {
                    return new String(Base64.getUrlDecoder().decode(data.asString()), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        for (JsonNode child : part.path("parts")) {
            String found = find(child, mimeType, depth + 1);
            if (found != null && !found.isBlank()) {
                return found;
            }
        }
        return null;
    }

    static String stripHtml(String html) {
        String text = DROPPED_BLOCKS.matcher(html).replaceAll(" ");
        text = BREAKS.matcher(text).replaceAll("\n");
        text = TAGS.matcher(text).replaceAll(" ");
        return text.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
    }

    private static String tidy(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[ \\t\\u00A0]+", " ")
                .replaceAll(" ?\\n ?", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .strip();
    }

    static String cut(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "\n[cut: the message goes on]";
    }

    /**
     * One plain-text message in UTF-8. Line breaks are taken out of every header value, so
     * nothing a model wrote into a subject or an address can start a header of its own.
     */
    static String rfc822(OutgoingMail mail) {
        List<String> lines = new ArrayList<>();
        lines.add("To: " + String.join(", ", mail.to().stream().map(MailText::headerValue).toList()));
        lines.add("Subject: " + encodedWord(headerValue(mail.subject())));
        if (mail.inReplyToHeader() != null && !mail.inReplyToHeader().isBlank()) {
            String reference = headerValue(mail.inReplyToHeader());
            lines.add("In-Reply-To: " + reference);
            lines.add("References: " + reference);
        }
        lines.add("MIME-Version: 1.0");
        lines.add("Content-Type: text/plain; charset=UTF-8");
        lines.add("Content-Transfer-Encoding: base64");
        lines.add("");
        lines.add(Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(mail.body().getBytes(StandardCharsets.UTF_8)));
        return String.join("\r\n", lines) + "\r\n";
    }

    static String headerValue(String raw) {
        return raw == null ? "" : HEADER_BREAK.matcher(raw).replaceAll(" ").strip();
    }

    /** RFC 2047, so a subject with an accent arrives as written. Plain ASCII is left alone. */
    private static String encodedWord(String value) {
        if (StandardCharsets.US_ASCII.newEncoder().canEncode(value)) {
            return value;
        }
        // An encoded word may be 75 characters at most, so a long subject goes out as several.
        List<String> words = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            String next = new String(Character.toChars(codePoint));
            if ((chunk + next).getBytes(StandardCharsets.UTF_8).length > 39) {
                words.add(word(chunk.toString()));
                chunk.setLength(0);
            }
            chunk.append(next);
            offset += Character.charCount(codePoint);
        }
        if (chunk.length() > 0) {
            words.add(word(chunk.toString()));
        }
        return String.join("\r\n ", words);
    }

    private static String word(String text) {
        return "=?UTF-8?B?" + Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)) + "?=";
    }
}
