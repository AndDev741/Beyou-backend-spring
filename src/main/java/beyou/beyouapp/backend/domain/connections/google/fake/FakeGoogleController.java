package beyou.beyouapp.backend.domain.connections.google.fake;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.domain.connections.approval.ApprovalOrigin;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalService;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalsDTO;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import beyou.beyouapp.backend.user.User;
import beyou.beyouapp.backend.domain.common.UserDateResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

/**
 * Two routes a browser test needs and the app never does. They exist only beside the fake
 * Google, so only where {@code connections.google.fake} is on, which the prod profile refuses.
 *
 * <p>In the running app a proposal is queued by the assistant during a conversation. The test
 * stack has no model to hold one with, so the first route queues the three kinds for the
 * signed-in caller. The second shows what the fake Google was asked to do, which is how a test
 * proves that approving a card went all the way out.
 */
@RestController
@RequestMapping("/e2e/assistant")
@Profile("!prod")
@ConditionalOnProperty(name = "connections.google.fake", havingValue = "true")
@RequiredArgsConstructor
public class FakeGoogleController {

    private final ApprovalService approvals;
    private final FakeGoogleApi google;
    private final AuthenticatedUser authenticatedUser;

    /** A word the test picks, so its three proposals can be told from another test's. */
    public record SampleRequest(
            @NotBlank @Size(max = 40) @Pattern(regexp = "[A-Za-z0-9 _-]+") String tag) {}

    @PostMapping("/sample-approvals")
    public ApprovalsDTO sampleApprovals(@Valid @RequestBody SampleRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        LocalDate tomorrow = UserDateResolver.today(user).plusDays(1);
        String tag = request.tag().strip();
        approvals.queueEvent(user, "Dentist " + tag, tomorrow, LocalTime.of(18, 0), LocalTime.of(19, 0),
                "Check-up", "Main street 12", "You said the check-up is tomorrow evening",
                ApprovalOrigin.CHAT, null);
        approvals.queueMail(user, List.of("ana@example.com"), "Thursday call " + tag,
                "Hi Ana,\n\nThursday at 15:00 works for me.\n\nThanks", "fakemail1",
                "Ana asked to move Thursday's call", ApprovalOrigin.PASS, null);
        approvals.queueTask(user, "Buy a gift " + tag, tomorrow, LocalTime.of(9, 30), null,
                "The birthday is this weekend", ApprovalOrigin.PASS, null);
        return approvals.list(user.getId());
    }

    /** Every event and mail the fake Google took since the server started, whoever sent it. */
    @GetMapping("/google-outbox")
    public Map<String, Object> outbox() {
        Map<String, Object> outbox = new LinkedHashMap<>();
        outbox.put("events", google.insertedEvents().stream().map(event -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("title", event.title());
            map.put("date", String.valueOf(event.date()));
            map.put("start", event.start() == null ? null : event.start().toString());
            map.put("end", event.end() == null ? null : event.end().toString());
            return map;
        }).toList());
        outbox.put("mail", google.sentMail().stream().map(mail -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("to", mail.to());
            map.put("subject", mail.subject());
            map.put("body", mail.body());
            return map;
        }).toList());
        return outbox;
    }
}
