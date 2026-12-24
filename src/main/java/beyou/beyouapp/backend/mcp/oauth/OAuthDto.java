package beyou.beyouapp.backend.mcp.oauth;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import jakarta.validation.constraints.NotNull;

/** The JSON of the sign-in: snake_case shapes the OAuth RFCs fix, camelCase ones the web app reads. */
public final class OAuthDto {

    private OAuthDto() {
    }

    /** RFC 7591. Fields this server has no use for are ignored. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Registration(@JsonProperty("client_name") String clientName,
            @JsonProperty("redirect_uris") List<String> redirectUris) {
    }

    public record Registered(@JsonProperty("client_id") String clientId,
            @JsonProperty("client_name") String clientName,
            @JsonProperty("redirect_uris") List<String> redirectUris,
            @JsonProperty("grant_types") List<String> grantTypes,
            @JsonProperty("response_types") List<String> responseTypes,
            @JsonProperty("token_endpoint_auth_method") String tokenEndpointAuthMethod,
            @JsonProperty("client_id_issued_at") long clientIdIssuedAt) {
    }

    public record Tokens(@JsonProperty("access_token") String accessToken,
            @JsonProperty("token_type") String tokenType,
            @JsonProperty("expires_in") long expiresIn,
            @JsonProperty("refresh_token") String refreshToken,
            String scope) {
    }

    public record Error(String error, @JsonProperty("error_description") String errorDescription) {
    }

    /**
     * What the consent page shows.
     *
     * @param app         what the app calls itself, which proves nothing
     * @param returnsTo   the host the answer goes to, which is the part to trust
     * @param local       the answer goes to a program on the person's own machine
     * @param outsideApps the apps the person has connected to Beyou, by name; empty hides the choice
     */
    public record Consent(String app, String returnsTo, boolean local, List<String> outsideApps) {
    }

    /** What the person chose. Both permissions are asked for: one left out of the request is a no. */
    public record Decision(@NotNull Boolean approve, Boolean write, Boolean outsideApps) {
    }

    /** Where the browser goes next, with the code or the refusal attached. */
    public record Redirect(String redirect) {
    }

    /** One connected agent, as the settings show it. */
    public record Agent(UUID id, String app, boolean write, boolean outsideApps, Instant connectedAt,
            Instant lastUsedAt) {
    }

    /** The page's state: the address to give an agent, and the ones that were let in. */
    public record Agents(String address, List<Agent> agents) {
    }
}
