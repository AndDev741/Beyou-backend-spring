package beyou.beyouapp.backend.domain.connections.dto;

import java.util.List;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.GoogleSource;

/**
 * What the Connected apps block shows: whether the server can connect anything at all, and the
 * state of the one Google account.
 *
 * @param available false when the server has no Google client. The clients hide the button
 */
public record ConnectionsDTO(boolean available, Google google) {

    /**
     * @param account        the Google address, or null when nothing is connected
     * @param needsReconnect Google refused the stored grant; the person has to connect again
     * @param sources        always both, Google Calendar first
     */
    public record Google(boolean connected, String account, boolean needsReconnect, List<Source> sources) {}

    /**
     * @param level   what the person chose, never above what Google granted
     * @param granted the levels Google has given scopes for; one outside it needs a consent trip
     */
    public record Source(GoogleSource source, ConnectionLevel level, List<ConnectionLevel> granted) {}
}
