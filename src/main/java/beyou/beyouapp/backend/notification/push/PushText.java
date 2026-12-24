package beyou.beyouapp.backend.notification.push;

/**
 * The words of a notification, in the account's language.
 *
 * <p>Fixed sentences and a count, on purpose. A notification is shown on a locked screen and
 * travels through Firebase, so it never carries what the assistant read or wrote: no subject
 * line, no sender, no title of a proposal. The app shows those once it is open.
 *
 * <p>The wording follows the app's own: "note" and "recado" as in the banner on the dashboard,
 * "waiting" and "esperando" as in the queue's heading.
 */
final class PushText {

    static final String TITLE = "Beyou";

    private PushText() {}

    /** The assistant's own check wrote a note, with this many proposals beside it. */
    static String note(String language, int proposals) {
        boolean pt = portuguese(language);
        if (proposals <= 0) {
            return pt ? "O assistente deixou um recado para você."
                    : "The assistant left you a note.";
        }
        if (proposals == 1) {
            return pt ? "O assistente deixou um recado, e 1 coisa está esperando o seu OK."
                    : "The assistant left you a note, and 1 thing is waiting for your OK.";
        }
        return pt ? "O assistente deixou um recado, e " + proposals + " coisas estão esperando o seu OK."
                : "The assistant left you a note, and " + proposals + " things are waiting for your OK.";
    }

    /** This many proposals wait for an answer. */
    static String waiting(String language, int proposals) {
        boolean pt = portuguese(language);
        if (proposals == 1) {
            return pt ? "1 coisa do assistente está esperando o seu OK."
                    : "1 thing from the assistant is waiting for your OK.";
        }
        return pt ? proposals + " coisas do assistente estão esperando o seu OK."
                : proposals + " things from the assistant are waiting for your OK.";
    }

    private static boolean portuguese(String language) {
        return language != null && language.strip().toLowerCase(java.util.Locale.ROOT).startsWith("pt");
    }
}
