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
import beyou.beyouapp.backend.domain.connections.befree.BefreeConnectionService;
import beyou.beyouapp.backend.domain.connections.dto.BefreeCompleteRequest;
import beyou.beyouapp.backend.domain.connections.dto.BefreeStartRequest;
import beyou.beyouapp.backend.domain.connections.dto.BefreeStartResponse;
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
 * Outside apps a person connects to the assistant: Google, covering Google Calendar and Gmail,
 * each with its own level, and beFree (the owner's finance ledger) for the accounts that are
 * shown it.
 *
 * <p>Every route needs a session, {@code complete} included: Google and beFree return to the
 * web app, which is signed in, and the phone gets Google's answer through a deep link into a
 * signed-in app. There is no public callback on this server.
 *
 * <p>Every answer carries the whole block, both providers, so a client replaces what it shows
 * with what came back. The beFree routes answer {@code CONNECTION_UNAVAILABLE} to an account
 * that is not shown beFree, the same as on a server that has none.
 */
@RestController
@RequestMapping("/connections")
@RequiredArgsConstructor
public class ConnectionsController {

    private final GoogleConnectionService connections;
    private final BefreeConnectionService befree;
    private final AuthenticatedUser authenticatedUser;

    @GetMapping
    public ConnectionsDTO get() {
        User user = authenticatedUser.getAuthenticatedUser();
        return connections.get(user.getId()).withBefree(befree.get(user));
    }

    @PostMapping("/google/start")
    public GoogleStartResponse start(@RequestBody @Valid GoogleStartRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        return new GoogleStartResponse(
                connections.start(user, request.calendar(), request.gmail(), request.client()));
    }

    @PostMapping("/google/complete")
    public ConnectionsDTO complete(@RequestBody @Valid GoogleCompleteRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        return connections.complete(user, request.code(), request.state()).withBefree(befree.get(user));
    }

    @PutMapping("/google/sources/{source}")
    public ConnectionsDTO setLevel(@PathVariable GoogleSource source, @RequestBody @Valid SourceLevelRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        return connections.setLevel(user.getId(), source, request.level()).withBefree(befree.get(user));
    }

    @DeleteMapping("/google")
    public ConnectionsDTO disconnect() {
        User user = authenticatedUser.getAuthenticatedUser();
        return connections.disconnect(user.getId()).withBefree(befree.get(user));
    }

    // ---- beFree ----

    @PostMapping("/befree/start")
    public BefreeStartResponse startBefree(@RequestBody @Valid BefreeStartRequest request) {
        return new BefreeStartResponse(befree.start(authenticatedUser.getAuthenticatedUser(), request.level()));
    }

    @PostMapping("/befree/complete")
    public ConnectionsDTO completeBefree(@RequestBody @Valid BefreeCompleteRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        ConnectionsDTO.Befree connected = befree.complete(user, request.code(), request.state());
        return connections.get(user.getId()).withBefree(connected);
    }

    @PutMapping("/befree/level")
    public ConnectionsDTO setBefreeLevel(@RequestBody @Valid SourceLevelRequest request) {
        User user = authenticatedUser.getAuthenticatedUser();
        ConnectionsDTO.Befree changed = befree.setLevel(user, request.level());
        return connections.get(user.getId()).withBefree(changed);
    }

    @DeleteMapping("/befree")
    public ConnectionsDTO disconnectBefree() {
        User user = authenticatedUser.getAuthenticatedUser();
        ConnectionsDTO.Befree gone = befree.disconnect(user);
        return connections.get(user.getId()).withBefree(gone);
    }
}
