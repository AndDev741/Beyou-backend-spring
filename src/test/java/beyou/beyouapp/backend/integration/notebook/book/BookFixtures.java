package beyou.beyouapp.backend.integration.notebook.book;

import java.io.ByteArrayOutputStream;
import java.util.HashSet;
import java.util.UUID;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.mock.web.MockMultipartFile;

import beyou.beyouapp.backend.domain.common.XpProgress;
import beyou.beyouapp.backend.domain.routine.snapshot.XpDecayStrategy;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.user.UserRepository;

/** A small book made on the spot with PDFBox (never a binary in the repo), and a user to own it. */
final class BookFixtures {

    private BookFixtures() {}

    /** The text on page {@code n} of {@link #book}: a sentence that names its page, for search and pinning. */
    static String pageText(int n) {
        return switch (n % 4) {
            case 1 -> "Page " + n + ". TCP congestion control halves the window when a segment is lost.";
            case 2 -> "Page " + n + ". Slow start doubles the congestion window every round trip.";
            case 3 -> "Page " + n + ". The receiver advertises its window so the sender never floods it.";
            default -> "Page " + n + ". Fast retransmit resends after three duplicate acknowledgements.";
        };
    }

    /** A PDF of {@code pages} pages of real text, a few lines each. */
    static byte[] book(int pages) throws Exception {
        return book(pages, -1, null);
    }

    /** The same book with one more line on page {@code specialPage}, for a word no other page has. */
    static byte[] book(int pages, int specialPage, String specialLine) throws Exception {
        return specialPage < 1 ? book(pages, java.util.Map.of())
                : book(pages, java.util.Map.of(specialPage, java.util.List.of(specialLine)));
    }

    /** {@code count} lines of filler, enough to make a page read as several chunks. */
    static java.util.List<String> filler(int count) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (int k = 1; k <= count; k++) {
            lines.add("Long page line " + k + " says window scaling lets a receiver offer more buffer.");
        }
        return lines;
    }

    /** The book with extra lines on some pages. */
    static byte[] book(int pages, java.util.Map<Integer, java.util.List<String>> extraLines) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int n = 1; n <= pages; n++) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    content.newLineAtOffset(72, 700);
                    content.showText(pageText(n));
                    content.newLineAtOffset(0, -18);
                    content.showText("Networks carry packets between hosts, one hop at a time.");
                    for (String line : extraLines.getOrDefault(n, java.util.List.of())) {
                        content.newLineAtOffset(0, -14);
                        content.showText(line);
                    }
                    content.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    static MockMultipartFile upload(String name, byte[] bytes) {
        return new MockMultipartFile("file", name, "application/pdf", bytes);
    }

    static User newUser(UserRepository users, String tag) {
        User u = new User();
        u.setName(tag);
        u.setEmail(tag + "-" + UUID.randomUUID() + "@test.com");
        u.setPassword("password123");
        u.setGoogleAccount(false);
        u.setTimezone("UTC");
        u.setCompletedDays(new HashSet<>());
        u.setXpDecayStrategy(XpDecayStrategy.GRADUAL);
        u.setXpProgress(new XpProgress(0D, 0, 0D, 50D));
        return users.saveAndFlush(u);
    }
}
