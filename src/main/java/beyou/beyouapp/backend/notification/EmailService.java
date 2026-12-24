package beyou.beyouapp.backend.notification;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Year;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

import beyou.beyouapp.backend.domain.feedback.FeedbackCategory;
import beyou.beyouapp.backend.domain.feedback.event.FeedbackRepliedEvent;
import beyou.beyouapp.backend.domain.feedback.event.FeedbackSubmittedEvent;
import beyou.beyouapp.backend.notification.engagement.NudgeDecision;
import beyou.beyouapp.backend.user.UserLanguage;
import beyou.beyouapp.backend.user.event.UserRegisteredEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.util.HtmlUtils;

import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
@RequiredArgsConstructor
public class EmailService {
    private final JavaMailSender mailSender;

    @Value("${mail.from}")
    private String fromAddress;

    @Value("${frontend.url}")
    private String frontendUrl;

    public void sendPasswordResetEmail(String to, String resetLink, Duration ttl, String language) {
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");

            helper.setTo(to);
            helper.setFrom(fromAddress);
            helper.setSubject(resolveSubject(language));
            helper.setText(buildHtmlBody(resetLink, ttl, language), true);

            mailSender.send(mimeMessage);
        } catch (Exception e) {
            throw new RuntimeException("Failed to send email", e);
        }
    }

    @Async
    @EventListener
    public void handleUserRegistered(UserRegisteredEvent event) {
        sendVerificationEmail(event.getEmail(), event.getVerificationToken(), event.getLanguage());
    }

    /**
     * R13/KD8 — acknowledge a submission that is already stored.
     *
     * {@code AFTER_COMMIT} is the whole point: a rolled-back submission never
     * produces mail, and this runs after the write is durable, on another
     * thread, so nothing here can cost the user their submission. The catch is
     * belt-and-braces on top of that — a dead transport must stay a log line.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleFeedbackSubmitted(FeedbackSubmittedEvent event) {
        try {
            sendFeedbackAcknowledgementEmail(
                    event.getRecipientEmail(),
                    event.getCategory(),
                    event.getBody(),
                    event.getRecipientLanguage());
        } catch (Exception e) {
            log.error("Failed to send the acknowledgement for feedback {}", event.getFeedbackId(), e);
        }

        // Its own try, deliberately: the receipt and the alert answer to
        // different people, and a dead mailbox on one side must not silence
        // the other.
        try {
            sendFeedbackInboxAlertEmails(event.getAdminRecipients(), event.getFeedbackId());
        } catch (Exception e) {
            log.error("Failed to alert the inbox about feedback {}", event.getFeedbackId(), e);
        }
    }

    /**
     * R14/R15/KD4 — deliver a written reply. Only a reply reaches the user:
     * there is no listener for a status transition, by design.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleFeedbackReplied(FeedbackRepliedEvent event) {
        try {
            sendFeedbackReplyEmail(
                    event.getRecipientEmail(),
                    event.getOriginalBody(),
                    event.getReplyBody(),
                    event.getRecipientLanguage());
        } catch (Exception e) {
            log.error("Failed to send the reply mail for feedback {}", event.getFeedbackId(), e);
        }
    }

    public void sendFeedbackAcknowledgementEmail(String to, FeedbackCategory category, String body, String language) {
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");

            helper.setTo(to);
            helper.setFrom(fromAddress);
            helper.setSubject(resolveFeedbackAcknowledgementSubject(language));
            helper.setText(buildFeedbackAcknowledgementHtmlBody(category, body, language), true);

            mailSender.send(mimeMessage);
        } catch (Exception e) {
            throw new RuntimeException("Failed to send feedback acknowledgement email", e);
        }
    }

    public void sendFeedbackReplyEmail(String to, String originalBody, String replyBody, String language) {
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");

            helper.setTo(to);
            helper.setFrom(fromAddress);
            helper.setSubject(resolveFeedbackReplySubject(language));
            helper.setText(buildFeedbackReplyHtmlBody(originalBody, replyBody, language), true);

            mailSender.send(mimeMessage);
        } catch (Exception e) {
            throw new RuntimeException("Failed to send feedback reply email", e);
        }
    }

    /**
     * Tell whoever runs the console that something arrived.
     *
     * One message per admin rather than one message addressed to all of them:
     * a shared To: line shows each admin the others' addresses, and a single
     * bad mailbox would take the whole send down with it. Here a failure costs
     * one recipient and is logged with the address that failed.
     *
     * The mail carries a link and nothing else — no category, no submitter, and
     * above all none of what the user wrote. Feedback text can be personal, and
     * routing it into a mail provider to save one click is a bad trade. The
     * console is one tap away and already holds the whole thread.
     */
    public void sendFeedbackInboxAlertEmails(List<String> recipients, UUID feedbackId) {
        if (recipients == null || recipients.isEmpty()) {
            log.debug("No admin recipients to alert about feedback {}", feedbackId);
            return;
        }

        String consoleLink = frontendLink("/admin/feedback");

        for (String recipient : recipients) {
            try {
                MimeMessage mimeMessage = mailSender.createMimeMessage();
                MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");

                helper.setTo(recipient);
                helper.setFrom(fromAddress);
                helper.setSubject("New feedback in the Beyou inbox");
                helper.setText(buildFeedbackInboxAlertHtmlBody(consoleLink), true);

                mailSender.send(mimeMessage);
            } catch (Exception e) {
                log.error("Failed to alert {} about feedback {}", recipient, feedbackId, e);
            }
        }
    }

    /**
     * English only, and not by oversight. Every other template here branches on
     * the reader's language because it is addressed to a user; this one is
     * addressed to whoever operates the product, is two sentences long, and its
     * payload is a URL. A second translation would be upkeep with no reader.
     */
    private String buildFeedbackInboxAlertHtmlBody(String consoleLink) {
        String template = """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Level up your life.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">Someone just sent feedback</h2>
                                            <p style="color:#374151;line-height:1.6;">
                                                It is waiting in the console. Open the inbox to read it and reply.
                                            </p>

                                            <table cellpadding="0" cellspacing="0" style="margin:30px 0;">
                                                <tr>
                                                    <td align="center" bgcolor="#0082E1" style="border-radius:8px;">
                                                        <a href="%s"
                                                           style="display:inline-block;padding:14px 28px;color:#ffffff;
                                                                  font-size:16px;text-decoration:none;font-weight:bold;">
                                                            Open the feedback inbox
                                                        </a>
                                                    </td>
                                                </tr>
                                            </table>

                                            <p style="color:#6b7280;font-size:14px;line-height:1.5;">
                                                If the button does not work, paste this into your browser:<br/>
                                                <a href="%s" style="color:#0082E1;word-break:break-all;">%s</a>
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                You get this because your account holds the admin role.
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    &copy; %d Beyou. Keep evolving.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """;

        return template.formatted(consoleLink, consoleLink, consoleLink, Year.now().getValue());
    }

    private String buildFeedbackAcknowledgementHtmlBody(FeedbackCategory category, String body, String language) {
        String normalizedLanguage = normalizeLanguage(language);
        String template = normalizedLanguage.equals("pt")
            ? """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Evolua sua vida.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">Recebemos seu feedback</h2>
                                            <p style="color:#374151;line-height:1.6;">
                                                Recebemos o que voce nos enviou e uma pessoa de verdade vai ler.
                                                Se houver algo a responder, a resposta chega neste mesmo email.
                                            </p>

                                            <p style="color:#6b7280;font-size:14px;margin-bottom:6px;">
                                                Categoria: <strong>%s</strong>
                                            </p>

                                            <div style="background:#f5f7fa;border-left:4px solid #0082E1;
                                                        border-radius:8px;padding:16px;margin:10px 0 30px 0;">
                                                <p style="color:#374151;line-height:1.6;margin:0;white-space:pre-wrap;">%s</p>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Nao e preciso responder a este email. Ele so confirma que sua mensagem chegou.
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                Obrigado por ajudar a melhorar o Beyou.
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    &copy; %d Beyou. Continue evoluindo.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """
            : """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Level up your life.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">We got your feedback</h2>
                                            <p style="color:#374151;line-height:1.6;">
                                                Your message reached us and a real person will read it.
                                                If there is something to answer, the answer arrives at this same address.
                                            </p>

                                            <p style="color:#6b7280;font-size:14px;margin-bottom:6px;">
                                                Category: <strong>%s</strong>
                                            </p>

                                            <div style="background:#f5f7fa;border-left:4px solid #0082E1;
                                                        border-radius:8px;padding:16px;margin:10px 0 30px 0;">
                                                <p style="color:#374151;line-height:1.6;margin:0;white-space:pre-wrap;">%s</p>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                No need to reply to this email — it only confirms your message arrived.
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                Thank you for helping make Beyou better.
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    &copy; %d Beyou. Keep evolving.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """;

        return template.formatted(
                resolveCategoryLabel(category, normalizedLanguage),
                escape(body),
                Year.now().getValue());
    }

    private String buildFeedbackReplyHtmlBody(String originalBody, String replyBody, String language) {
        String normalizedLanguage = normalizeLanguage(language);
        String template = normalizedLanguage.equals("pt")
            ? """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Evolua sua vida.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">Respondemos seu feedback</h2>

                                            <div style="background:#f5f7fa;border-left:4px solid #0082E1;
                                                        border-radius:8px;padding:16px;margin:10px 0 30px 0;">
                                                <p style="color:#374151;line-height:1.6;margin:0;white-space:pre-wrap;">%s</p>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;margin-bottom:6px;">
                                                Sobre o que voce nos enviou:
                                            </p>

                                            <div style="border-left:4px solid #e5e7eb;padding:0 16px;margin:0 0 30px 0;">
                                                <p style="color:#9ca3af;line-height:1.6;margin:0;white-space:pre-wrap;">%s</p>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Quer continuar a conversa? Basta responder a este email.
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                Obrigado por ajudar a melhorar o Beyou.
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    &copy; %d Beyou. Continue evoluindo.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """
            : """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Level up your life.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">We replied to your feedback</h2>

                                            <div style="background:#f5f7fa;border-left:4px solid #0082E1;
                                                        border-radius:8px;padding:16px;margin:10px 0 30px 0;">
                                                <p style="color:#374151;line-height:1.6;margin:0;white-space:pre-wrap;">%s</p>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;margin-bottom:6px;">
                                                About what you sent us:
                                            </p>

                                            <div style="border-left:4px solid #e5e7eb;padding:0 16px;margin:0 0 30px 0;">
                                                <p style="color:#9ca3af;line-height:1.6;margin:0;white-space:pre-wrap;">%s</p>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Want to keep the conversation going? Just reply to this email.
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                Thank you for helping make Beyou better.
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    &copy; %d Beyou. Keep evolving.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """;

        return template.formatted(escape(replyBody), escape(originalBody), Year.now().getValue());
    }

    private String resolveFeedbackAcknowledgementSubject(String language) {
        return normalizeLanguage(language).equals("pt")
            ? "Recebemos seu feedback - Beyou"
            : "We got your feedback - Beyou";
    }

    private String resolveFeedbackReplySubject(String language) {
        return normalizeLanguage(language).equals("pt")
            ? "Respondemos seu feedback - Beyou"
            : "We replied to your feedback - Beyou";
    }

    private String resolveCategoryLabel(FeedbackCategory category, String normalizedLanguage) {
        boolean pt = normalizedLanguage.equals("pt");
        if (category == null) {
            return pt ? "Outro" : "Other";
        }
        return switch (category) {
            case BUG -> pt ? "Problema" : "Bug";
            case FEATURE_REQUEST -> pt ? "Sugestao" : "Feature request";
            case OTHER -> pt ? "Outro" : "Other";
        };
    }

    /**
     * User- and admin-written text goes into an HTML document, so it is escaped
     * rather than trusted. A missing body renders as empty, never as "null".
     */
    private String escape(String text) {
        return text == null ? "" : HtmlUtils.htmlEscape(text);
    }

    /**
     * Absolute link into the web app. One place, because {@code FRONTEND_URL}
     * is configured with a trailing slash locally and without one in some
     * deployments, and every caller that re-derives that ends up shipping a
     * double slash the day the other form is used.
     *
     * @param path a leading-slash path, e.g. {@code /admin/feedback}
     */
    private String frontendLink(String path) {
        String base = frontendUrl == null ? "" : frontendUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + path;
    }

    public void sendVerificationEmail(String to, String token, String language) {
        try {
            String verifyLink = frontendLink("/auth/verify?token=" + token);

            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");

            helper.setTo(to);
            helper.setFrom(fromAddress);
            helper.setSubject(resolveVerificationSubject(language));
            helper.setText(buildVerificationHtmlBody(verifyLink, language), true);

            mailSender.send(mimeMessage);
        } catch (Exception e) {
            throw new RuntimeException("Failed to send verification email", e);
        }
    }

    private String buildVerificationHtmlBody(String verifyLink, String language) {
        String normalizedLanguage = normalizeLanguage(language);
        String template = normalizedLanguage.equals("pt")
            ? """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Evolua sua vida.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">Verifique seu email</h2>
                                            <p style="color:#374151;line-height:1.6;">
                                                Bem-vindo ao Beyou! Para completar seu cadastro, por favor verifique seu email
                                                clicando no botao abaixo.
                                            </p>

                                            <div style="text-align:center;margin:30px 0;">
                                                <a href="%s"
                                                   style="background-color:#0082E1;
                                                          color:#ffffff;
                                                          padding:14px 28px;
                                                          text-decoration:none;
                                                          border-radius:10px;
                                                          font-weight:bold;
                                                          display:inline-block;">
                                                    Verificar meu email
                                                </a>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Este link expira em <strong>24 horas</strong>.
                                            </p>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Se voce nao criou uma conta no Beyou, pode ignorar este email.
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                Se o botao nao funcionar, copie e cole este link no seu navegador:
                                                <br/>
                                                <a href="%s" style="color:#0082E1;word-break:break-all;">%s</a>
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    &copy; %d Beyou. Continue evoluindo.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """
            : """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Level up your life.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">Verify your email</h2>
                                            <p style="color:#374151;line-height:1.6;">
                                                Welcome to Beyou! To complete your registration, please verify your email
                                                by clicking the button below.
                                            </p>

                                            <div style="text-align:center;margin:30px 0;">
                                                <a href="%s"
                                                   style="background-color:#0082E1;
                                                          color:#ffffff;
                                                          padding:14px 28px;
                                                          text-decoration:none;
                                                          border-radius:10px;
                                                          font-weight:bold;
                                                          display:inline-block;">
                                                    Verify my email
                                                </a>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                This link expires in <strong>24 hours</strong>.
                                            </p>

                                            <p style="color:#6b7280;font-size:14px;">
                                                If you did not create a Beyou account, you can safely ignore this email.
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                If the button doesn't work, copy and paste this link into your browser:
                                                <br/>
                                                <a href="%s" style="color:#0082E1;word-break:break-all;">%s</a>
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    &copy; %d Beyou. Keep evolving.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """;

        return template.formatted(verifyLink, verifyLink, verifyLink, Year.now().getValue());
    }

    private String resolveVerificationSubject(String language) {
        return normalizeLanguage(language).equals("pt")
            ? "Verifique seu email - Beyou"
            : "Verify your email - Beyou";
    }

    private String buildHtmlBody(String resetLink, Duration ttl, String language) {
        long minutes = ttl.toMinutes();

        String normalizedLanguage = normalizeLanguage(language);
        String template = normalizedLanguage.equals("pt")
            ? """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">✨ Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Evolua sua vida.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">Esqueceu sua senha?</h2>
                                            <p style="color:#374151;line-height:1.6;">
                                                Sem problemas até os melhores heróis esquecem coisas às vezes.
                                                Vamos te colocar de volta no caminho para você não perder sua sequência de XP 😉
                                            </p>

                                            <p style="color:#374151;line-height:1.6;">
                                                Clique no botão abaixo para redefinir sua senha:
                                            </p>

                                            <div style="text-align:center;margin:30px 0;">
                                                <a href="%s"
                                                   style="background-color:#0082E1;
                                                          color:#ffffff;
                                                          padding:14px 28px;
                                                          text-decoration:none;
                                                          border-radius:10px;
                                                          font-weight:bold;
                                                          display:inline-block;">
                                                    Redefinir minha senha 🚀
                                                </a>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                ⏳ Este link expira em <strong>%d minutos</strong>.
                                            </p>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Não foi você? Sem problemas.
                                                Você pode ignorar este email sua conta continua protegida.
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                Se o botão não funcionar, copie e cole este link no seu navegador:
                                                <br/>
                                                <a href="%s" style="color:#0082E1;word-break:break-all;">%s</a>
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    © %d Beyou. Continue evoluindo.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """
            : """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">✨ Beyou</h1>
                                            <p style="margin:5px 0 0 0;color:#6b7280;">Level up your life.</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:20px;">
                                            <h2 style="color:#111827;">Forgot your password?</h2>
                                            <p style="color:#374151;line-height:1.6;">
                                                No worries even the best heroes forget things sometimes.
                                                Let’s get you back on track so you don’t lose your XP streak 😉
                                            </p>

                                            <p style="color:#374151;line-height:1.6;">
                                                Click the button below to reset your password:
                                            </p>

                                            <div style="text-align:center;margin:30px 0;">
                                                <a href="%s"
                                                   style="background-color:#0082E1;
                                                          color:#ffffff;
                                                          padding:14px 28px;
                                                          text-decoration:none;
                                                          border-radius:10px;
                                                          font-weight:bold;
                                                          display:inline-block;">
                                                    Reset My Password 🚀
                                                </a>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                ⏳ This link expires in <strong>%d minutes</strong>.
                                            </p>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Didn’t request this? No problem.
                                                You can safely ignore this email your account is still protected.
                                            </p>

                                            <hr style="margin:30px 0;border:none;border-top:1px solid #e5e7eb;"/>

                                            <p style="color:#9ca3af;font-size:12px;line-height:1.5;">
                                                If the button doesn’t work, copy and paste this link into your browser:
                                                <br/>
                                                <a href="%s" style="color:#0082E1;word-break:break-all;">%s</a>
                                            </p>
                                        </td>
                                    </tr>

                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    © %d Beyou. Keep evolving.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """;

        return template.formatted(resetLink, minutes, resetLink, resetLink, Year.now().getValue());
    }

    private String normalizeLanguage(String language) {
        return UserLanguage.orDefault(language);
    }

    private String resolveSubject(String language) {
        return normalizeLanguage(language).equals("pt")
            ? "Redefina sua senha Beyou 🔐✨"
            : "Reset your Beyou password 🔐✨";
    }

    /**
     * The code that unlocks account deletion.
     *
     * No link and no button, unlike every other mail here: a deletion must not be
     * one careless click away from an inbox. The code has to be carried back to the
     * app by hand, which is what makes it a second, deliberate step.
     */
    public void sendAccountDeletionCodeEmail(String to, String code, Duration ttl, String language) {
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");

            helper.setTo(to);
            helper.setFrom(fromAddress);
            helper.setSubject(resolveAccountDeletionSubject(language));
            helper.setText(buildAccountDeletionHtmlBody(code, ttl, language), true);

            mailSender.send(mimeMessage);
        } catch (Exception e) {
            throw new RuntimeException("Failed to send email", e);
        }
    }

    private String resolveAccountDeletionSubject(String language) {
        return normalizeLanguage(language).equals("pt")
            ? "Seu código para apagar a conta Beyou"
            : "Your code to delete your Beyou account";
    }

    private String buildAccountDeletionHtmlBody(String code, Duration ttl, String language) {
        long minutes = ttl.toMinutes();
        String template = normalizeLanguage(language).equals("pt")
            ? """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">
                                    <tr>
                                        <td>
                                            <h1 style="color:#111827;font-size:22px;margin:0 0 16px;">
                                                Você pediu para apagar sua conta
                                            </h1>

                                            <p style="color:#374151;line-height:1.6;">
                                                Digite este código no app para continuar:
                                            </p>

                                            <div style="text-align:center;margin:30px 0;">
                                                <span style="display:inline-block;
                                                             background:#f3f4f6;
                                                             color:#111827;
                                                             font-size:32px;
                                                             letter-spacing:10px;
                                                             font-weight:bold;
                                                             padding:16px 28px;
                                                             border-radius:12px;">%s</span>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                ⏳ O código expira em <strong>%d minutos</strong>.
                                            </p>

                                            <p style="color:#374151;line-height:1.6;">
                                                Apagar a conta remove tudo: hábitos, rotinas, metas, histórico e XP.
                                                Não dá para desfazer.
                                            </p>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Não foi você? Então não faça nada. Sem este código ninguém apaga sua
                                                conta, e vale trocar sua senha por segurança.
                                            </p>
                                        </td>
                                    </tr>
                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    © %d Beyou. Continue evoluindo.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """
            : """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">
                                    <tr>
                                        <td>
                                            <h1 style="color:#111827;font-size:22px;margin:0 0 16px;">
                                                You asked to delete your account
                                            </h1>

                                            <p style="color:#374151;line-height:1.6;">
                                                Type this code into the app to continue:
                                            </p>

                                            <div style="text-align:center;margin:30px 0;">
                                                <span style="display:inline-block;
                                                             background:#f3f4f6;
                                                             color:#111827;
                                                             font-size:32px;
                                                             letter-spacing:10px;
                                                             font-weight:bold;
                                                             padding:16px 28px;
                                                             border-radius:12px;">%s</span>
                                            </div>

                                            <p style="color:#6b7280;font-size:14px;">
                                                ⏳ The code expires in <strong>%d minutes</strong>.
                                            </p>

                                            <p style="color:#374151;line-height:1.6;">
                                                Deleting your account removes everything: habits, routines, goals,
                                                history and XP. It cannot be undone.
                                            </p>

                                            <p style="color:#6b7280;font-size:14px;">
                                                Wasn't you? Then do nothing. Nobody can delete your account without
                                                this code, and it is worth changing your password.
                                            </p>
                                        </td>
                                    </tr>
                                </table>

                                <p style="margin-top:20px;color:#9ca3af;font-size:12px;">
                                    © %d Beyou. Keep growing.
                                </p>

                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """;

        return template.formatted(escape(code), minutes, Year.now().getValue());
    }


    /**
     * The seventh mail, and the first one nobody asked for.
     *
     * <p>Every other mail in this class answers something the user just did. This one
     * arrives unprompted, which changes what it owes the reader: a reason it was sent, a
     * number that makes the reason concrete, and a way to stop it that does not require
     * signing in. All three are below, and the unsubscribe line is not optional decoration
     * — it is the thing that makes sending this at all defensible.
     *
     * <p>Throws rather than swallowing, unlike the feedback mails. The caller records the
     * send only after this returns, so a swallowed failure would write a row claiming the
     * mail went out and silently suppress the nudge for the rest of the day.
     */
    public void sendEngagementNudge(String to, NudgeDecision nudge, String unsubscribeToken, String language) {
        try {
            String unsubscribeLink = frontendLink("/unsubscribe?token=" + unsubscribeToken);

            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");

            helper.setTo(to);
            helper.setFrom(fromAddress);
            helper.setSubject(resolveNudgeSubject(nudge, language));
            helper.setText(buildNudgeHtmlBody(nudge, unsubscribeLink, language), true);

            // The header mail clients read to offer their own "unsubscribe" button, so a
            // reader who does not trust a link in a message still has a one-click way out.
            // Gmail and Outlook both surface it, and its absence is one of the things that
            // pushes bulk mail towards the spam folder.
            mimeMessage.addHeader("List-Unsubscribe", "<" + unsubscribeLink + ">");

            mailSender.send(mimeMessage);
        } catch (Exception e) {
            throw new RuntimeException("Failed to send engagement nudge", e);
        }
    }

    /**
     * The subject carries the number, because the subject is all most people read. "Your
     * streak" is a label; "1 day from your record of 23" is a reason to open it.
     */
    private String resolveNudgeSubject(NudgeDecision nudge, String language) {
        boolean pt = normalizeLanguage(language).equals("pt");

        return switch (nudge.kind()) {
            case XP_RECOVERY_WINDOW -> pt
                    ? "Ultimo dia para recuperar " + formatDay(nudge.expiringDay(), true)
                    : "Last day to recover " + formatDay(nudge.expiringDay(), false);
            case STREAK_RECORD_AT_RISK -> {
                if (nudge.isRecordWithinReach()) {
                    yield pt
                            ? "Voce esta batendo seu recorde de " + nudge.bestStreak() + " dias"
                            : "You are beating your record of " + nudge.bestStreak() + " days";
                }
                yield pt
                        ? "Sua sequencia de " + nudge.currentStreak() + " dias termina hoje"
                        : "Your " + nudge.currentStreak() + "-day streak ends today";
            }
            case SECOND_BRAIN_WEEKLY_REVIEW, SECOND_BRAIN_DRIFT -> throw notANudge(nudge);
        };
    }

    /**
     * The two Second Brain kinds share the send log with the nudges and nothing else: they are
     * worded by {@link #sendSecondBrainWeeklyReview} and {@link #sendSecondBrainDrift}. A
     * {@link NudgeDecision} carrying one of them is a bug in the caller, and failing here means
     * no mail goes out and no send is recorded.
     */
    private static IllegalArgumentException notANudge(NudgeDecision nudge) {
        return new IllegalArgumentException(nudge.kind() + " is not an engagement nudge");
    }

    /** ISO, not a localised long form: unambiguous, and no month-name table to maintain. */
    private String formatDay(LocalDate day, boolean pt) {
        return day == null ? "" : day.toString();
    }

    private String buildNudgeHtmlBody(NudgeDecision nudge, String unsubscribeLink, String language) {
        boolean pt = normalizeLanguage(language).equals("pt");
        String headline = HtmlUtils.htmlEscape(nudgeHeadline(nudge, pt));
        String body = HtmlUtils.htmlEscape(nudgeBody(nudge, pt));
        String cta = pt ? "Abrir o Beyou" : "Open Beyou";
        String appLink = frontendLink("/dashboard");

        String unsubscribeLine = pt
                ? "Voce recebeu isto porque os e-mails sobre a sua rotina estao ligados. "
                  + "<a href=\"%s\" style=\"color:#6b7280;\">Cancelar</a> — "
                  + "os e-mails que voce pede, como troca de senha, continuam funcionando."
                : "You are getting this because emails about your routine are switched on. "
                  + "<a href=\"%s\" style=\"color:#6b7280;\">Turn them off</a> — "
                  + "emails you ask for, like password resets, still work.";

        return """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:10px;">
                                            <h2 style="color:#111827;">%s</h2>
                                            <p style="color:#374151;line-height:1.6;">%s</p>

                                            <div style="text-align:center;margin:30px 0;">
                                                <a href="%s"
                                                   style="background-color:#0082E1;
                                                          color:#ffffff;
                                                          padding:14px 28px;
                                                          text-decoration:none;
                                                          border-radius:10px;
                                                          font-weight:bold;
                                                          display:inline-block;">%s</a>
                                            </div>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:10px;border-top:1px solid #e5e7eb;">
                                            <p style="color:#6b7280;font-size:12px;line-height:1.6;margin:16px 0 0 0;">%s</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td align="center" style="padding-top:24px;">
                                            <p style="color:#9ca3af;font-size:11px;margin:0;">Beyou &copy; %s</p>
                                        </td>
                                    </tr>

                                </table>
                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """.formatted(headline, body, appLink, cta,
                        unsubscribeLine.formatted(unsubscribeLink), Year.now());
    }

    /**
     * The headline says what is at stake. Not "hello" and not the product's name — the
     * reader already knows who is writing.
     */
    private String nudgeHeadline(NudgeDecision nudge, boolean pt) {
        return switch (nudge.kind()) {
            case XP_RECOVERY_WINDOW -> pt
                    ? "Hoje e o ultimo dia para recuperar " + nudge.expiringDay()
                    : "Today is the last day to recover " + nudge.expiringDay();
            case STREAK_RECORD_AT_RISK -> nudge.isRecordWithinReach()
                    ? (pt ? "Seu recorde esta em jogo" : "Your record is on the line")
                    : (pt ? "Sua sequencia termina hoje" : "Your streak ends today");
            case SECOND_BRAIN_WEEKLY_REVIEW, SECOND_BRAIN_DRIFT -> throw notANudge(nudge);
        };
    }

    /**
     * The body carries the numbers and nothing else. No encouragement, no exclamation
     * marks: the reader is an adult who set themselves a routine, and the useful thing to
     * tell them is what the situation actually is.
     */
    private String nudgeBody(NudgeDecision nudge, boolean pt) {
        return switch (nudge.kind()) {
            case XP_RECOVERY_WINDOW -> pt
                    ? ("Voce ainda pode marcar o que ficou aberto em " + nudge.expiringDay()
                       + ", valendo " + nudge.remainingXpPercent() + "% do XP. Depois de hoje esse dia fecha "
                       + "e nao volta mais.")
                    : ("You can still check off what was left open on " + nudge.expiringDay()
                       + ", worth " + nudge.remainingXpPercent() + "% of the XP. After today that day closes "
                       + "for good.");
            case STREAK_RECORD_AT_RISK -> {
                if (nudge.isRecordWithinReach()) {
                    yield pt
                            ? ("Voce esta em " + nudge.currentStreak() + " dias, no seu melhor de "
                               + nudge.bestStreak() + ". Hoje esta agendado e ainda esta em aberto.")
                            : ("You are at " + nudge.currentStreak() + " days, matching your best of "
                               + nudge.bestStreak() + ". Today is a scheduled day and it is still open.");
                }
                yield pt
                        ? ("Voce esta em " + nudge.currentStreak() + " dias e seu recorde e "
                           + nudge.bestStreak() + ". Hoje esta agendado e ainda esta em aberto.")
                        : ("You are at " + nudge.currentStreak() + " days, against your record of "
                           + nudge.bestStreak() + ". Today is a scheduled day and it is still open.");
            }
            case SECOND_BRAIN_WEEKLY_REVIEW, SECOND_BRAIN_DRIFT -> throw notANudge(nudge);
        };
    }

    // ---- Second Brain: the week's closing and a drift question ----

    /**
     * The week's closing, for an account that turned Second Brain mail on and has not opened
     * the review on the page.
     *
     * <p>Unprompted like the nudge, so it owes the reader the same three things: why it came,
     * a number that makes it concrete, and a way to stop it without signing in. Throws rather
     * than swallowing, like the nudge and for its reason: the caller records the send only
     * after this returns.
     */
    public void sendSecondBrainWeeklyReview(String to, SecondBrainReviewMail review, String unsubscribeToken,
                                            String language) {
        boolean pt = normalizeLanguage(language).equals("pt");
        String subject = review.percent() == null
                ? (pt ? "Sua semana no Beyou" : "Your week on Beyou")
                : (pt ? "Sua semana no Beyou: " + review.percent() + "% da rotina"
                      : "Your week on Beyou: " + review.percent() + "% of your routine");
        sendSecondBrainMail(to, subject,
                pt ? "Sua semana fechou" : "Your week is closed",
                secondBrainReviewLines(review, pt),
                pt ? "Abrir a sua semana" : "Open your week",
                unsubscribeToken, pt, "weekly review");
    }

    /**
     * A drift question the person left unanswered in the app. The subject names the thing the
     * first question is about, because the subject is all most people read.
     *
     * @param subjectName the habit's or the goal's name, as the person typed it
     * @param questions   the open drift questions' own text, already in the account's language
     */
    public void sendSecondBrainDrift(String to, String subjectName, List<String> questions,
                                     String unsubscribeToken, String language) {
        boolean pt = normalizeLanguage(language).equals("pt");
        // Control characters are flattened first: the name is user input headed for a mail header.
        String flat = subjectName == null ? "" : subjectName.replaceAll("\\p{Cntrl}", " ").strip();
        sendSecondBrainMail(to,
                (pt ? "Uma pergunta sobre " : "A question about ") + flat,
                pt ? "O Beyou tem uma pergunta para você" : "Beyou has a question for you",
                questions,
                pt ? "Responder no Beyou" : "Answer on Beyou",
                unsubscribeToken, pt, "drift question");
    }

    /**
     * The body of the review mail, one sentence per line: the routine against the week before,
     * what slipped, how much held, the goals. The paragraph goes last, when there is one. The
     * record this reads has no mood in it, so none can end up here.
     */
    private static List<String> secondBrainReviewLines(SecondBrainReviewMail review, boolean pt) {
        List<String> lines = new java.util.ArrayList<>();
        if (review.percent() != null) {
            String line = pt
                    ? "Você fez " + review.percent() + "% da sua rotina."
                    : "You did " + review.percent() + "% of your routine.";
            if (review.previousPercent() != null) {
                line += pt
                        ? " Na semana anterior foram " + review.previousPercent() + "%."
                        : " The week before it was " + review.previousPercent() + "%.";
            }
            lines.add(line);
        }
        if (!review.slipping().isEmpty()) {
            lines.add((pt ? "Ficaram para trás: " : "Slipping: ") + String.join(", ", review.slipping()) + ".");
        }
        if (review.steady() == 1) {
            lines.add(pt ? "1 item se manteve firme a semana toda." : "1 item held steady all week.");
        } else if (review.steady() > 1) {
            lines.add(review.steady()
                    + (pt ? " itens se mantiveram firmes a semana toda." : " items held steady all week."));
        }
        if (!review.completed().isEmpty()) {
            lines.add((pt ? "Metas concluídas: " : "Goals completed: ")
                    + String.join(", ", review.completed()) + ".");
        }
        if (!review.moved().isEmpty()) {
            List<String> moved = review.moved().stream().map(goal -> {
                String unit = goal.unit() == null || goal.unit().isBlank() ? "" : " " + goal.unit().strip();
                return goal.name() + (pt
                        ? " (de " + mailNumber(goal.from(), true) + " para " + mailNumber(goal.to(), true) + unit + ")"
                        : " (" + mailNumber(goal.from(), false) + " to " + mailNumber(goal.to(), false) + unit + ")");
            }).toList();
            lines.add((pt ? "Metas que andaram: " : "Goals that moved: ") + String.join(", ", moved) + ".");
        }
        if (review.paragraph() != null && !review.paragraph().isBlank()) {
            lines.add(review.paragraph().strip());
        }
        if (lines.isEmpty()) {
            lines.add(pt ? "O fechamento da sua semana está pronto." : "Your week's closing is ready.");
        }
        return lines;
    }

    /** A count without a trailing .0, and with a decimal comma in Portuguese. */
    private static String mailNumber(double value, boolean pt) {
        String text = value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
        return pt ? text.replace('.', ',') : text;
    }

    /**
     * One Second Brain mail: a headline, the lines as paragraphs, a button to the Second Brain
     * page and the way out. The nudge's layout, since both arrive unprompted and should read
     * as the same sender.
     *
     * <p>The unsubscribe link is the nudge's own, and it turns the nudges off too
     * ({@code NotificationPreferencesService.unsubscribeByToken}). The footer says so, because
     * a link that stops more than it claims is the kind of surprise that gets a sender marked
     * as spam.
     *
     * @param lines plain text, escaped here: they carry names, questions and a paragraph the
     *              person or a model wrote
     */
    private void sendSecondBrainMail(String to, String subject, String headline, List<String> lines, String cta,
                                     String unsubscribeToken, boolean pt, String what) {
        try {
            String unsubscribeLink = frontendLink("/unsubscribe?token=" + unsubscribeToken);
            String footer = (pt
                    ? "Você recebeu este e-mail porque ligou os e-mails do Segundo Cérebro. "
                      + "<a href=\"%s\" style=\"color:#6b7280;\">Desligar</a>: os e-mails sobre a sua rotina "
                      + "param junto. Os e-mails que você pede, como a troca de senha, continuam chegando."
                    : "You are getting this because you turned on Second Brain emails. "
                      + "<a href=\"%s\" style=\"color:#6b7280;\">Turn them off</a>, and the emails about your "
                      + "routine stop with them. Emails you ask for, like password resets, still work.")
                    .formatted(unsubscribeLink);
            StringBuilder paragraphs = new StringBuilder();
            for (String line : lines) {
                paragraphs.append("<p style=\"color:#374151;line-height:1.6;\">").append(escape(line)).append("</p>\n");
            }

            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");
            helper.setTo(to);
            helper.setFrom(fromAddress);
            helper.setSubject(subject);
            helper.setText("""
                    <html>
                    <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                        <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                            <tr>
                                <td align="center">
                                    <table width="600" cellpadding="0" cellspacing="0"
                                           style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                        <tr>
                                            <td align="center" style="padding-bottom:20px;">
                                                <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                            </td>
                                        </tr>

                                        <tr>
                                            <td style="padding-top:10px;">
                                                <h2 style="color:#111827;">%s</h2>
                                                %s
                                                <div style="text-align:center;margin:30px 0;">
                                                    <a href="%s"
                                                       style="background-color:#0082E1;
                                                              color:#ffffff;
                                                              padding:14px 28px;
                                                              text-decoration:none;
                                                              border-radius:10px;
                                                              font-weight:bold;
                                                              display:inline-block;">%s</a>
                                                </div>
                                            </td>
                                        </tr>

                                        <tr>
                                            <td style="padding-top:10px;border-top:1px solid #e5e7eb;">
                                                <p style="color:#6b7280;font-size:12px;line-height:1.6;margin:16px 0 0 0;">%s</p>
                                            </td>
                                        </tr>

                                        <tr>
                                            <td align="center" style="padding-top:24px;">
                                                <p style="color:#9ca3af;font-size:11px;margin:0;">Beyou &copy; %s</p>
                                            </td>
                                        </tr>

                                    </table>
                                </td>
                            </tr>
                        </table>
                    </body>
                    </html>
                    """.formatted(escape(headline), paragraphs, frontendLink("/second-brain"), escape(cta),
                            footer, Year.now()), true);

            // The header mail clients read to offer their own "unsubscribe" button, as on the nudge.
            mimeMessage.addHeader("List-Unsubscribe", "<" + unsubscribeLink + ">");

            mailSender.send(mimeMessage);
        } catch (Exception e) {
            throw new RuntimeException("Failed to send Second Brain " + what, e);
        }
    }

    private static final DateTimeFormatter REMINDER_TIME = DateTimeFormatter.ofPattern("HH:mm");

    /**
     * The calendar reminder that got no reaction in the browser.
     *
     * <p>Not a nudge, so it carries no unsubscribe token: the user set this reminder themselves,
     * and the off switch for these mails lives with the other reminder settings, which the
     * footer links to. The title and note are the user's own words and are escaped like every
     * other user-written text in these mails.
     *
     * <p>Throws rather than swallowing, like the nudge: the caller marks the task as mailed only
     * after this returns, and a swallowed failure would mark a reminder that never arrived.
     *
     * @param time the task's own time, or null for an untimed task
     */
    public void sendCalendarReminder(String to, String title, String note, LocalDate date, LocalTime time,
                                     String language) {
        try {
            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, true, "UTF-8");

            helper.setTo(to);
            helper.setFrom(fromAddress);
            helper.setSubject(resolveCalendarReminderSubject(title, language));
            helper.setText(buildCalendarReminderHtmlBody(title, note, date, time, language), true);

            mailSender.send(mimeMessage);
        } catch (Exception e) {
            throw new RuntimeException("Failed to send calendar reminder", e);
        }
    }

    /**
     * The title is the subject, because it is the reminder. Control characters are flattened to
     * spaces first: the title is user input headed for a mail header.
     */
    private String resolveCalendarReminderSubject(String title, String language) {
        String flat = title == null ? "" : title.replaceAll("\\p{Cntrl}", " ").strip();
        return normalizeLanguage(language).equals("pt")
            ? "Lembrete: " + flat
            : "Reminder: " + flat;
    }

    private String buildCalendarReminderHtmlBody(String title, String note, LocalDate date, LocalTime time,
                                                 String language) {
        boolean pt = normalizeLanguage(language).equals("pt");
        // ISO for the date, like the nudge mails: unambiguous in both languages.
        String when = time == null
            ? (pt ? "Marcado para " + date + "." : "Set for " + date + ".")
            : (pt ? "Marcado para " + date + " às " + time.format(REMINDER_TIME) + "."
                  : "Set for " + date + " at " + time.format(REMINDER_TIME) + ".");
        String noteBlock = note == null || note.isBlank()
            ? ""
            : "<p style=\"color:#6b7280;line-height:1.6;white-space:pre-line;\">" + escape(note) + "</p>";
        String cta = pt ? "Abrir o calendário" : "Open the calendar";
        String calendarLink = frontendLink("/calendar?date=" + date);
        String settingsLink = frontendLink("/configuration");
        String footer = pt
            ? "Você recebeu este e-mail porque os lembretes por e-mail estão ligados e ninguém abriu "
              + "este lembrete no navegador. Para desligar, vá em "
              + "<a href=\"%s\" style=\"color:#6b7280;\">Configurações</a>, na parte de Lembretes."
            : "You got this because reminder emails are on and this reminder was not opened in the "
              + "browser. To turn them off, go to "
              + "<a href=\"%s\" style=\"color:#6b7280;\">Configuration</a>, under Reminders.";

        return """
                <html>
                <body style="margin:0;padding:0;background-color:#f5f7fa;font-family:Arial,Helvetica,sans-serif;">
                    <table width="100%%" cellpadding="0" cellspacing="0" style="padding:40px 0;">
                        <tr>
                            <td align="center">
                                <table width="600" cellpadding="0" cellspacing="0"
                                       style="background:#ffffff;border-radius:16px;padding:40px;box-shadow:0 10px 30px rgba(0,0,0,0.08);">

                                    <tr>
                                        <td align="center" style="padding-bottom:20px;">
                                            <h1 style="margin:0;color:#0082E1;">Beyou</h1>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:10px;">
                                            <h2 style="color:#111827;">%s</h2>
                                            <p style="color:#374151;line-height:1.6;">%s</p>
                                            %s

                                            <div style="text-align:center;margin:30px 0;">
                                                <a href="%s"
                                                   style="background-color:#0082E1;
                                                          color:#ffffff;
                                                          padding:14px 28px;
                                                          text-decoration:none;
                                                          border-radius:10px;
                                                          font-weight:bold;
                                                          display:inline-block;">%s</a>
                                            </div>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td style="padding-top:10px;border-top:1px solid #e5e7eb;">
                                            <p style="color:#6b7280;font-size:12px;line-height:1.6;margin:16px 0 0 0;">%s</p>
                                        </td>
                                    </tr>

                                    <tr>
                                        <td align="center" style="padding-top:24px;">
                                            <p style="color:#9ca3af;font-size:11px;margin:0;">Beyou &copy; %s</p>
                                        </td>
                                    </tr>

                                </table>
                            </td>
                        </tr>
                    </table>
                </body>
                </html>
                """.formatted(escape(title), escape(when), noteBlock, calendarLink, cta,
                        footer.formatted(settingsLink), Year.now());
    }

}
