package beyou.beyouapp.backend.notification.push.fake;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.notification.push.PushService;
import lombok.RequiredArgsConstructor;

/**
 * Two routes a test needs and the app never does, beside the fake sender and only there: one
 * runs the reminder now, since the test stack switches its timer off, and one shows what a
 * phone was sent.
 */
@RestController
@RequestMapping("/e2e/push")
@Profile("!prod")
@ConditionalOnProperty(name = "push.fake", havingValue = "true")
@RequiredArgsConstructor
public class FakePushController {

    private final PushService push;
    private final FakePushSender sender;

    /** Runs the reminder for every account, as the timer would. */
    @PostMapping("/remind")
    public Map<String, Object> remind() {
        return Map.of("told", push.remind());
    }

    /** What the phone holding this token was sent since the server started, oldest first. */
    @GetMapping("/outbox")
    public List<Map<String, Object>> outbox(@RequestParam String token) {
        return sender.sentTo(token).stream().map(message -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("title", message.title());
            map.put("body", message.body());
            map.put("data", message.data());
            map.put("channel", message.channel());
            return map;
        }).toList();
    }
}
