package beyou.beyouapp.backend.domain.connections.befree.fake;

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
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

/**
 * Two routes a browser test needs and the app never does, beside the fake beFree and only
 * there. The shape of {@code FakeGoogleController}, for the same reason: the test stack has no
 * model to propose a change with, so the first route queues one for the signed-in caller, and
 * the second shows what the fake ledger was asked to do.
 */
@RestController
@RequestMapping("/e2e/assistant")
@Profile("!prod")
@ConditionalOnProperty(name = "connections.befree.fake", havingValue = "true")
@RequiredArgsConstructor
public class FakeBefreeController {

    private final ApprovalService approvals;
    private final FakeBefreeApi befree;
    private final AuthenticatedUser authenticatedUser;

    /** A word the test picks, so its proposal can be told from another test's. */
    public record SampleRequest(
            @NotBlank @Size(max = 40) @Pattern(regexp = "[A-Za-z0-9 _-]+") String tag) {}

    /** Needs beFree connected at "read and act", like the assistant's own tool. */
    @PostMapping("/befree-sample-approval")
    public ApprovalsDTO sampleApproval(@Valid @RequestBody SampleRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        String tag = request.tag().strip();
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("amount", -12.5);
        arguments.put("description", "Lunch " + tag);
        arguments.put("category", "Food");
        approvals.queueBefree(user, FakeBefreeApi.ADD_TRANSACTION, arguments, "Record lunch " + tag + ": 12.50 EUR",
                "You said you paid for lunch today", ApprovalOrigin.CHAT, null);
        return approvals.list(user.getId());
    }

    /** Every change the fake beFree took since the server started, whoever asked. */
    @GetMapping("/befree-ledger")
    public List<Map<String, Object>> ledger() {
        return befree.ledger().stream().map(change -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("tool", change.tool());
            map.put("arguments", change.arguments());
            return map;
        }).toList();
    }
}
