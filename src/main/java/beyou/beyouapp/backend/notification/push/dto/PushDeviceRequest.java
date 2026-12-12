package beyou.beyouapp.backend.notification.push.dto;

import beyou.beyouapp.backend.notification.push.PushDevice;
import beyou.beyouapp.backend.notification.push.PushPlatform;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** A phone saying which token reaches it. Sent again whenever the app starts or the token changes. */
public record PushDeviceRequest(
        @NotBlank @Size(max = PushDevice.TOKEN_MAX) String token,
        @NotNull PushPlatform platform) {

    /** The token sends to a phone, so it stays out of every log line that prints a request. */
    @Override
    public String toString() {
        return "PushDeviceRequest[platform=" + platform + "]";
    }
}
