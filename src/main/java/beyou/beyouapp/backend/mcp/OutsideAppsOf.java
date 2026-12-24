package beyou.beyouapp.backend.mcp;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.domain.connections.ConnectionLevel;
import beyou.beyouapp.backend.domain.connections.GoogleConnectionService;
import beyou.beyouapp.backend.domain.connections.GoogleSource;
import beyou.beyouapp.backend.domain.connections.befree.BefreeConnectionService;
import beyou.beyouapp.backend.domain.connections.notion.NotionConnectionService;
import beyou.beyouapp.backend.user.User;
import lombok.RequiredArgsConstructor;

/** The apps a person connected to Beyou and left switched on, by the names they go by. */
@Component
@RequiredArgsConstructor
public class OutsideAppsOf {

    private final GoogleConnectionService google;
    private final BefreeConnectionService befree;
    private final NotionConnectionService notion;

    public List<String> names(User user) {
        List<String> names = new ArrayList<>();
        if (google.level(user.getId(), GoogleSource.GOOGLE_CALENDAR) != ConnectionLevel.OFF) {
            names.add("Google Calendar");
        }
        if (google.level(user.getId(), GoogleSource.GMAIL) != ConnectionLevel.OFF) {
            names.add("Gmail");
        }
        if (befree.usableBy(user)) {
            names.add("beFree");
        }
        if (notion.usableBy(user)) {
            names.add("Notion");
        }
        return names;
    }
}
