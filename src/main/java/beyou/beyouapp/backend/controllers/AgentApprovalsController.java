package beyou.beyouapp.backend.controllers;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.domain.connections.approval.ApprovalDTO;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalService;
import beyou.beyouapp.backend.domain.connections.approval.ApprovalsDTO;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;

/**
 * The approval queue as the person sees it. Approve is the only route in the server that
 * writes to somebody's Google Calendar or sends mail in their name, and no tool can call it.
 */
@RestController
@RequestMapping("/agent/approvals")
@RequiredArgsConstructor
public class AgentApprovalsController {

    private final ApprovalService approvals;
    private final AuthenticatedUser authenticatedUser;

    @GetMapping
    public ApprovalsDTO list() {
        return approvals.list(authenticatedUser.getAuthenticatedUser().getId());
    }

    @PostMapping("/{id}/approve")
    public ApprovalDTO approve(@PathVariable UUID id) {
        return approvals.approve(authenticatedUser.getAuthenticatedUser(), id);
    }

    @PostMapping("/{id}/reject")
    public ApprovalDTO reject(@PathVariable UUID id) {
        return approvals.reject(authenticatedUser.getAuthenticatedUser().getId(), id);
    }
}
