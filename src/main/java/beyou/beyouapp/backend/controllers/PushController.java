package beyou.beyouapp.backend.controllers;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.notification.push.PushService;
import beyou.beyouapp.backend.notification.push.dto.PushDeviceRequest;
import beyou.beyouapp.backend.notification.push.dto.PushForgetRequest;
import beyou.beyouapp.backend.notification.push.dto.PushStatusDTO;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * A phone registering for the assistant's notifications, and leaving again.
 *
 * <p>The token travels in a body on both writes. In an address it would land in access logs,
 * and a token is all it takes to send to that phone.
 */
@RestController
@RequiredArgsConstructor
public class PushController {

    private final PushService push;
    private final AuthenticatedUser authenticatedUser;

    @GetMapping("/notification/push")
    public ResponseEntity<PushStatusDTO> status() {
        authenticatedUser.getAuthenticatedUser();
        return ResponseEntity.ok(new PushStatusDTO(push.available()));
    }

    /** Idempotent: the app sends its token on every start, and a token it already sent is refreshed. */
    @PutMapping("/notification/push/device")
    public ResponseEntity<Void> register(@RequestBody @Valid PushDeviceRequest request) {
        push.register(authenticatedUser.getAuthenticatedUser(), request.token(), request.platform());
        return ResponseEntity.noContent().build();
    }

    /** POST with a body, since a DELETE carrying one is dropped by some clients on the way. */
    @PostMapping("/notification/push/device/forget")
    public ResponseEntity<Void> forget(@RequestBody @Valid PushForgetRequest request) {
        push.forget(authenticatedUser.getAuthenticatedUser(), request.token());
        return ResponseEntity.noContent().build();
    }
}
