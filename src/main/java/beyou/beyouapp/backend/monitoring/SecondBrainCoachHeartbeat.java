package beyou.beyouapp.backend.monitoring;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Signals that the Second Brain coach pass finished.
 *
 * <p>For the reason the nudge pass has one: a pass that stops running looks exactly like a week
 * in which nobody drifted. No review is written for an account away from the page, no question
 * is asked, no mail goes out, and nobody complains about any of it.
 *
 * <p>Off by default, like its siblings: with no {@code monitoring.heartbeat.coach-url}
 * configured every call is a no-op and no outbound request is ever made.
 */
@Component
public class SecondBrainCoachHeartbeat extends JobHeartbeat {

    @Autowired
    public SecondBrainCoachHeartbeat(@Value("${monitoring.heartbeat.coach-url:}") String coachUrl) {
        this(coachUrl, RestClient.builder().requestFactory(requestFactory()).build());
    }

    /**
     * Injection seam for tests, which supply a {@code MockRestServiceServer}-backed client.
     * Not a Spring candidate: {@code @Autowired} above picks the other one.
     */
    public SecondBrainCoachHeartbeat(String coachUrl, RestClient restClient) {
        super(coachUrl, restClient, "Second Brain coach job", "monitoring.heartbeat.coach-url");
    }
}
