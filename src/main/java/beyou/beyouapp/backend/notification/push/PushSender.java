package beyou.beyouapp.backend.notification.push;

import java.util.Map;

/**
 * The one way a notification leaves for a phone. {@link FcmPushSender} talks to Firebase Cloud
 * Messaging; the stand-in under {@code fake/} keeps what it was given, for the tests.
 */
public interface PushSender {

    /** What became of one message to one phone. */
    enum Result {
        /** Firebase took it. Delivery itself is Firebase's and the phone's business. */
        SENT,
        /** The token is no longer valid: the app was removed or its token replaced. */
        GONE,
        /** Anything else. Nothing is retried: a push about something waiting is not worth a queue. */
        FAILED
    }

    /**
     * @param token   the phone's registration token
     * @param title   the notification's first line
     * @param body    its text. Never anything read from mail, a calendar or another app
     * @param data    what the app is told when the person taps it
     * @param channel the Android channel the notification is shown on
     */
    record Message(String token, String title, String body, Map<String, String> data, String channel) {}

    /** False when this server has no way to send: no Firebase key was given to it. */
    boolean available();

    /** Never throws. A sender that is not {@link #available()} answers {@link Result#FAILED}. */
    Result send(Message message);
}
