package beyou.beyouapp.backend.domain.connections.dto;

import java.time.Instant;
import java.util.List;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.GoogleSource;

/**
 * What the Connected apps block shows: whether the server can connect anything at all, the
 * state of the one Google account, and beFree and Notion for the accounts that are shown them.
 *
 * @param available false when the server has no Google client. The clients hide the button
 * @param befree    null for every account that is not shown beFree (everyone but an
 *                  administrator, and everyone on a server with no beFree address). The
 *                  clients draw nothing for null
 * @param notion    null for every account that is not shown Notion, by the same rule
 */
public record ConnectionsDTO(boolean available, Google google, Befree befree, Notion notion) {

    /** The Google side alone, as {@code GoogleConnectionService} builds it. */
    public ConnectionsDTO(boolean available, Google google) {
        this(available, google, null, null);
    }

    public ConnectionsDTO withBefree(Befree befree) {
        return new ConnectionsDTO(available, google, befree, notion);
    }

    public ConnectionsDTO withNotion(Notion notion) {
        return new ConnectionsDTO(available, google, befree, notion);
    }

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

    /**
     * beFree, the owner's finance ledger.
     *
     * @param needsReconnect beFree refused the stored grant; the person has to connect again
     * @param level          what the person chose, never above what they allowed at beFree
     * @param granted        the levels beFree's grant covers: READ, or READ and ACT. Empty
     *                       while nothing is connected
     * @param connectedAt    null while nothing is connected
     */
    public record Befree(boolean connected, boolean needsReconnect, ConnectionLevel level,
            List<ConnectionLevel> granted, Instant connectedAt) {}

    /**
     * Notion, the person's notes and databases.
     *
     * @param workspace      the name of the workspace they picked on Notion's screen, or null
     *                       when nothing is connected or Notion gave none
     * @param needsReconnect Notion refused the stored grant; the person has to connect again
     * @param level          what the person chose
     * @param granted        the levels the grant covers. Notion's grant always covers both;
     *                       empty while nothing is connected
     * @param connectedAt    null while nothing is connected
     */
    public record Notion(boolean connected, String workspace, boolean needsReconnect, ConnectionLevel level,
            List<ConnectionLevel> granted, Instant connectedAt) {}
}
