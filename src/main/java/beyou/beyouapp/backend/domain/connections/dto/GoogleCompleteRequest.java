package beyou.beyouapp.backend.domain.connections.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** What Google handed back on the return address, passed on untouched. */
public record GoogleCompleteRequest(
        @NotBlank @Size(max = 2048) String code,
        @NotBlank @Size(max = 200) String state) {}
