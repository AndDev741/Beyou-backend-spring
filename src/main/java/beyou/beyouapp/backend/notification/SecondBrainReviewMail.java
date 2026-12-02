package beyou.beyouapp.backend.notification;

import java.util.List;

/**
 * What the weekly review mail says, already reduced to it.
 *
 * <p>Built by {@code SecondBrainCoachService} from a stored review, so {@link EmailService}
 * words a mail without knowing how a review is stored. It also makes one rule structural:
 * <b>no mood figure travels in a mail</b>, because this record has nowhere to put one. A mail
 * sits in an inbox other people can see, and how somebody felt last week is not for that.
 *
 * @param percent         the week's routine percent; null when the week had none
 * @param previousPercent the week before; null when nothing was asked then
 * @param slipping        names of the items that slipped, at most {@link #MAX_SLIPPING}
 * @param steady          how many items were done every time they came up
 * @param completed       names of the goals completed in the week
 * @param moved           the goals whose value moved
 * @param paragraph       the model's paragraph; null when there is none
 */
public record SecondBrainReviewMail(
    Integer percent,
    Integer previousPercent,
    List<String> slipping,
    int steady,
    List<String> completed,
    List<MovedGoal> moved,
    String paragraph
) {

    /** How many slipping items a mail names. The page has the rest. */
    public static final int MAX_SLIPPING = 3;

    public record MovedGoal(String name, double from, double to, String unit) {}
}
