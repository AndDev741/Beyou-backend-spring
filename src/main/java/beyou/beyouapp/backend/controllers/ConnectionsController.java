package beyou.beyouapp.backend.controllers;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.domain.connections.GoogleConnectionService;
import beyou.beyouapp.backend.domain.connections.GoogleSource;
import beyou.beyouapp.backend.domain.connections.dto.ConnectionsDTO;
import beyou.beyouapp.backend.domain.connections.dto.GoogleCompleteRequest;
import beyou.beyouapp.backend.domain.connections.dto.GoogleStartRequest;
import beyou.beyouapp.backend.domain.connections.dto.GoogleStartResponse;
import beyou.beyouapp.backend.domain.connections.dto.SourceLevelRequest;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import beyou.beyouapp.backend.user.User;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * Outside apps a person connects to the assistant. One provider so far: Google, covering
 * Google Calendar and Gmail, each with its own level.
 *
 * <p>Every route needs a session, {@code complete} included: Google returns to the web app,
 * which is signed in, and the phone gets the answer through a deep link into a signed-in app.
 * There is no public callback on this server.
 */
@RestController
@RequestMapping("/connections")
@RequiredArgsConstructor
public class ConnectionsController {

    private final GoogleConnectionService connections;
    private final AuthenticatedUser authenticatedUser;

    @GetMapping
    public ConnectionsDTO get() {
        return connections.get(authenticatedUser.getAuthenticatedUser().getId());
    }

    @PostMapping("/google/start")
    public GoogleStartResponse start(@RequestBody @Valid GoogleStartRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        return new GoogleStartResponse(
                connections.start(user, request.calendar(), request.gmail(), request.client()));
    }

    @PostMapping("/google/complete")
    public ConnectionsDTO complete(@RequestBody @Valid GoogleCompleteRequest request) {
        return connections.complete(authenticatedUser.getAuthenticatedUser(), request.code(), request.state());
    }

    @PutMapping("/google/sources/{source}")
    public ConnectionsDTO setLevel(@PathVariable GoogleSource source, @RequestBody @Valid SourceLevelRequest request) {
        return connections.setLevel(authenticatedUser.getAuthenticatedUser().getId(), source, request.level());
    }

    @DeleteMapping("/google")
    public ConnectionsDTO disconnect() {
        return connections.disconnect(authenticatedUser.getAuthenticatedUser().getId());
    }
}
