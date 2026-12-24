package beyou.beyouapp.backend.notification.push.dto;

import beyou.beyouapp.backend.notification.push.PushDevice;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** A phone turning its notifications off, or signing out. */
public record PushForgetRequest(@NotBlank @Size(max = PushDevice.TOKEN_MAX) String token) {

    @Override
    public String toString() {
        return "PushForgetRequest[]";
    }
}
