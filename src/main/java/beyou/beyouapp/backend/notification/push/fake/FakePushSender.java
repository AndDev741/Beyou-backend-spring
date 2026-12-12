package beyou.beyouapp.backend.notification.push.fake;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import beyou.beyouapp.backend.notification.push.PushSender;

/**
 * A Firebase that lives in memory, for the tests and the end-to-end stack. Switched on with
 * {@code push.fake=true} and refused under the {@code prod} profile.
 *
 * <p>It keeps every message it was given, and it can be told that a token stopped being valid
 * or that Firebase is failing, which are the two answers the code around it reacts to.
 */
@Component
@Profile("!prod")
@ConditionalOnProperty(name = "push.fake", havingValue = "true")
public class FakePushSender implements PushSender {

    private final List<Message> sent = new CopyOnWriteArrayList<>();
    private final Set<String> gone = ConcurrentHashMap.newKeySet();
    private volatile boolean failing;
    private volatile boolean available = true;

    @Override
    public boolean available() {
        return available;
    }

    @Override
    public Result send(Message message) {
        if (!available || failing) {
            return Result.FAILED;
        }
        if (gone.contains(message.token())) {
            return Result.GONE;
        }
        sent.add(message);
        return Result.SENT;
    }

    /** Every message taken so far, oldest first. */
    public List<Message> sent() {
        return List.copyOf(sent);
    }

    /** What one phone was sent, oldest first. */
    public List<Message> sentTo(String token) {
        return sent.stream().filter(message -> message.token().equals(token)).toList();
    }

    /** From now on this token answers as one whose app was removed. */
    public void retire(String token) {
        gone.add(token);
    }

    public void setFailing(boolean failing) {
        this.failing = failing;
    }

    /** False plays a server that was given no Firebase key. */
    public void setAvailable(boolean available) {
        this.available = available;
    }

    public void reset() {
        sent.clear();
        gone.clear();
        failing = false;
        available = true;
    }
}
