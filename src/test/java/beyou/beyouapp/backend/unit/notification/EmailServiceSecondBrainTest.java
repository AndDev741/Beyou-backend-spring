package beyou.beyouapp.backend.unit.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.util.HtmlUtils;

import beyou.beyouapp.backend.notification.EmailService;
import beyou.beyouapp.backend.notification.SecondBrainReviewMail;
import beyou.beyouapp.backend.notification.SecondBrainReviewMail.MovedGoal;
import jakarta.mail.BodyPart;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

/**
 * What the two Second Brain mails say, in both languages: the subject, the lines, the button
 * back to the page and the way to stop them. When each one is sent is {@code SecondBrainCoachIT}.
 *
 * <p>The HTML is dug out of the multipart by hand, as {@code CalendarReminderMailUnitTest} does
 * and for its reason.
 */
class EmailServiceSecondBrainTest {

    private static final String TOKEN = "tok-123";

    private JavaMailSender mailSender;
    private EmailService emailService;

    @BeforeEach
    void setUp() {
        mailSender = mock(JavaMailSender.class);
        when(mailSender.createMimeMessage()).thenAnswer(invocation ->
                new MimeMessage(Session.getInstance(new Properties())));
        emailService = new EmailService(mailSender);
        ReflectionTestUtils.setField(emailService, "fromAddress", "noreply@beyou.test");
        // Trailing slash on purpose: the links must not come out with a double slash.
        ReflectionTestUtils.setField(emailService, "frontendUrl", "https://app.beyou.test/");
    }

    private static SecondBrainReviewMail fullWeek() {
        return new SecondBrainReviewMail(80, 73, List.of("Gym", "Read"), 2, List.of("Run 5k"),
                List.of(new MovedGoal("Read 12 books", 3, 5, "books"), new MovedGoal("Save", 200.5, 700, " ")),
                "  A steady week. Try Tuesday for the gym.  ");
    }

    // ---- the weekly review ----

    @Test
    @DisplayName("English review: the percent is in the subject and the week is told a sentence a line")
    void theReviewInEnglish() throws Exception {
        emailService.sendSecondBrainWeeklyReview("someone@test.com", fullWeek(), TOKEN, "en");

        MimeMessage sent = captureSent();
        String html = htmlOf(sent);
        assertThat(sent.getSubject()).isEqualTo("Your week on Beyou: 80% of your routine");
        assertThat(html).contains("Your week is closed");
        assertThat(html).contains(">You did 80% of your routine. The week before it was 73%.</p>");
        assertThat(html).contains(">Slipping: Gym, Read.</p>");
        assertThat(html).contains(">2 items held steady all week.</p>");
        assertThat(html).contains(">Goals completed: Run 5k.</p>");
        assertThat(html).contains(">Goals that moved: Read 12 books (3 to 5 books), Save (200.5 to 700).</p>");
        assertThat(html).contains(">A steady week. Try Tuesday for the gym.</p>");
        assertThat(html).contains("href=\"https://app.beyou.test/second-brain\"").contains("Open your week");
        assertThat(html).contains("href=\"https://app.beyou.test/unsubscribe?token=tok-123\"")
                .contains("You are getting this because you turned on Second Brain emails.")
                .contains("the emails about your")
                .contains("routine stop with them");
        assertThat(sent.getHeader("List-Unsubscribe", null))
                .isEqualTo("<https://app.beyou.test/unsubscribe?token=tok-123>");
        assertThat(html.toLowerCase()).as("no mood in a mail").doesNotContain("mood");
    }

    @Test
    @DisplayName("Portuguese review: the same lines in Brazilian Portuguese, with a decimal comma")
    void theReviewInPortuguese() throws Exception {
        emailService.sendSecondBrainWeeklyReview("someone@test.com", fullWeek(), TOKEN, "pt");

        MimeMessage sent = captureSent();
        String html = readable(htmlOf(sent));
        assertThat(sent.getSubject()).isEqualTo("Sua semana no Beyou: 80% da rotina");
        assertThat(html).contains("Sua semana fechou");
        assertThat(html).contains(">Você fez 80% da sua rotina. Na semana anterior foram 73%.</p>");
        assertThat(html).contains(">Ficaram para trás: Gym, Read.</p>");
        assertThat(html).contains(">2 itens se mantiveram firmes a semana toda.</p>");
        assertThat(html).contains(">Metas concluídas: Run 5k.</p>");
        assertThat(html).contains(">Metas que andaram: Read 12 books (de 3 para 5 books), Save (de 200,5 para 700).</p>");
        assertThat(html).contains("Abrir a sua semana");
        assertThat(html).contains("Você recebeu este e-mail porque ligou os e-mails do Segundo Cérebro.")
                .contains(">Desligar</a>");
        assertThat(html.toLowerCase()).doesNotContain("humor");
    }

    @Test
    @DisplayName("a week with no routine has no percent in its subject, and a week with nothing to list still says something")
    void aReviewWithoutARoutine() throws Exception {
        emailService.sendSecondBrainWeeklyReview("someone@test.com",
                new SecondBrainReviewMail(null, null, List.of(), 1, List.of(), List.of(), null), TOKEN, "en");
        MimeMessage withOneSteady = captureSent();
        assertThat(withOneSteady.getSubject()).isEqualTo("Your week on Beyou");
        assertThat(htmlOf(withOneSteady)).contains(">1 item held steady all week.</p>").doesNotContain("% of your routine");

        setUp();
        emailService.sendSecondBrainWeeklyReview("someone@test.com",
                new SecondBrainReviewMail(null, null, List.of(), 0, List.of(), List.of(), " "), TOKEN, "pt");
        MimeMessage empty = captureSent();
        assertThat(empty.getSubject()).isEqualTo("Sua semana no Beyou");
        assertThat(readable(htmlOf(empty))).contains(">O fechamento da sua semana está pronto.</p>");

        setUp();
        emailService.sendSecondBrainWeeklyReview("someone@test.com",
                new SecondBrainReviewMail(50, null, List.of(), 0, List.of(), List.of(), null), TOKEN, "en");
        assertThat(htmlOf(captureSent())).as("a first week has nothing to compare with")
                .contains(">You did 50% of your routine.</p>");
    }

    // ---- the drift mail ----

    @Test
    @DisplayName("the drift mail is named after the thing, carries the questions as asked, and links to the page")
    void theDriftMail() throws Exception {
        emailService.sendSecondBrainDrift("someone@test.com", "Gym",
                List.of("You did \"Gym\" 1 of the last 4 times it came up. Did you stop, or is something else going on?",
                        "The goal \"Save 5000\" has fallen behind its pace. What is holding it back?"),
                TOKEN, "en");

        MimeMessage sent = captureSent();
        String html = htmlOf(sent);
        assertThat(sent.getSubject()).isEqualTo("A question about Gym");
        assertThat(html).contains("Beyou has a question for you");
        assertThat(html).contains(">You did &quot;Gym&quot; 1 of the last 4 times it came up. Did you stop, or is "
                + "something else going on?</p>");
        assertThat(html).contains("The goal &quot;Save 5000&quot; has fallen behind its pace.");
        assertThat(html).contains("href=\"https://app.beyou.test/second-brain\"").contains("Answer on Beyou");
        assertThat(html).contains("href=\"https://app.beyou.test/unsubscribe?token=tok-123\"");
    }

    @Test
    @DisplayName("the drift mail in Portuguese")
    void theDriftMailInPortuguese() throws Exception {
        emailService.sendSecondBrainDrift("someone@test.com", "Academia",
                List.of("Você fez \"Academia\" 1 das últimas 4 vezes. Parou, ou aconteceu outra coisa?"), TOKEN, "pt");

        MimeMessage sent = captureSent();
        assertThat(sent.getSubject()).isEqualTo("Uma pergunta sobre Academia");
        assertThat(readable(htmlOf(sent))).contains("O Beyou tem uma pergunta para você")
                .contains(">Você fez \"Academia\" 1 das últimas 4 vezes. Parou, ou aconteceu outra coisa?</p>")
                .contains("Responder no Beyou");
    }

    @Test
    @DisplayName("names and paragraphs are escaped, and a line break in a name cannot reach the subject header")
    void userTextIsEscaped() throws Exception {
        emailService.sendSecondBrainDrift("someone@test.com", "Gym\r\nBcc: x@y.z",
                List.of("<script>alert(1)</script>"), TOKEN, "en");

        MimeMessage sent = captureSent();
        // The raw header, not getSubject(): see CalendarReminderMailUnitTest.
        assertThat(sent.getHeader("Subject", null)).doesNotContain("\r").doesNotContain("\n");
        assertThat(sent.getSubject()).isEqualTo("A question about Gym  Bcc: x@y.z");
        assertThat(htmlOf(sent)).doesNotContain("<script>").contains("&lt;script&gt;");

        setUp();
        emailService.sendSecondBrainWeeklyReview("someone@test.com",
                new SecondBrainReviewMail(null, null, List.of("<b>Gym</b>"), 0, List.of(), List.of(),
                        "<img src=x onerror=alert(1)>"), TOKEN, "en");
        assertThat(htmlOf(captureSent())).doesNotContain("<b>Gym</b>").doesNotContain("<img")
                .contains("&lt;b&gt;Gym&lt;/b&gt;");
    }

    /** The coach pass records a mail only after this returns, so a failure has to reach it. */
    @Test
    @DisplayName("a send that fails throws, for both mails")
    void aFailedSendThrows() {
        doThrow(new MailSendException("smtp down")).when(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> emailService.sendSecondBrainWeeklyReview("someone@test.com", fullWeek(), TOKEN, "en"))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("weekly review");
        assertThatThrownBy(() -> emailService.sendSecondBrainDrift("someone@test.com", "Gym", List.of("q"), TOKEN, "en"))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("drift question");
    }

    // ---- helpers ----

    private MimeMessage captureSent() throws Exception {
        ArgumentCaptor<MimeMessage> captor = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(captor.capture());
        MimeMessage sent = captor.getValue();
        // What a real sender does before the wire; without it the parts carry no Content-Type.
        sent.saveChanges();
        return sent;
    }

    /**
     * The HTML as a mail client shows it. The service writes accented letters as entities, so
     * a Portuguese sentence is compared after they are turned back. The escaping test reads
     * the raw HTML.
     */
    private static String readable(String html) {
        return HtmlUtils.htmlUnescape(html);
    }

    private static String htmlOf(Part part) throws Exception {
        if (part.isMimeType("text/html")) {
            return (String) part.getContent();
        }
        if (part.getContent() instanceof Multipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart child = multipart.getBodyPart(i);
                String html = htmlOf(child);
                if (html != null) {
                    return html;
                }
            }
        }
        return null;
    }
}
