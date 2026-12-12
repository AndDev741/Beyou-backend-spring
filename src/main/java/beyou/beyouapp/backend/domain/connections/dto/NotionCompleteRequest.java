package beyou.beyouapp.backend.domain.connections.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * What Notion handed back on the return address, passed on untouched.
 *
 * @param iss who Notion says issued the code (RFC 9207). Optional; when it is there and names
 *            somebody else, the code is not traded
 */
public record NotionCompleteRequest(
        @NotBlank @Size(max = 2048) String code,
        @NotBlank @Size(max = 200) String state,
        @Size(max = 300) String iss) {}
