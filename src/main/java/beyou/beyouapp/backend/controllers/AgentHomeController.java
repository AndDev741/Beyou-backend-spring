package beyou.beyouapp.backend.controllers;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.domain.connections.pass.AgentHomeDTO;
import beyou.beyouapp.backend.domain.connections.pass.AgentHomeService;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassResultDTO;
import beyou.beyouapp.backend.domain.connections.pass.AgentPassService;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import beyou.beyouapp.backend.user.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;

/**
 * What the assistant's first screen reads on arrival, and the assistant's own pass: the
 * switch, and a run asked for by hand.
 */
@RestController
@RequestMapping("/agent")
@RequiredArgsConstructor
public class AgentHomeController {

    private final AgentHomeService home;
    private final AgentPassService pass;
    private final AuthenticatedUser authenticatedUser;

    public record ProactiveRequest(@NotNull Boolean enabled) {}

    @GetMapping("/home")
    public AgentHomeDTO home() {
        return home.home(authenticatedUser.getAuthenticatedUser().getId());
    }

    @PutMapping("/proactive")
    public AgentHomeDTO setProactive(@RequestBody @Valid ProactiveRequest request) {
        return home.setEnabled(authenticatedUser.getAuthenticatedUser().getId(), request.enabled());
    }

    /**
     * One pass, now. Holds the request for as long as Google and the model take, up to about
     * ninety seconds; the clients wait a hundred.
     */
    @PostMapping("/proactive/run")
    public AgentPassResultDTO run() {
        User user = authenticatedUser.getAuthenticatedUser();
        AgentPassService.Outcome outcome = pass.run(user, true);
        return new AgentPassResultDTO(outcome, home.home(user.getId()));
    }

    @PostMapping("/home/seen")
    public AgentHomeDTO seen() {
        UUID userId = authenticatedUser.getAuthenticatedUser().getId();
        return home.seen(userId);
    }
}
