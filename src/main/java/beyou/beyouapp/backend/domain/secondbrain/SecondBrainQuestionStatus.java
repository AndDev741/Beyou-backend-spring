package beyou.beyouapp.backend.domain.secondbrain;

/**
 * Where a question stands. Mirrored by {@code second_brain_questions_status_check}, last
 * widened in V49. Adding a value here without adding it there, in a new migration, makes every
 * write of the new status fail.
 */
public enum SecondBrainQuestionStatus {
    OPEN,
    ANSWERED,
    SKIPPED,
    /**
     * Written but not asked yet: a NEW_THING question created while
     * {@link SecondBrainQuestion#MAX_OPEN} were open. It waits in line and the next refill
     * with room opens it ({@link SecondBrainStore#seed}).
     *
     * <p>Server only. It does not count as open, the page and the prompts never see it, and it
     * never leaves in a {@code SecondBrainQuestionDTO}. It still counts for "once per thing",
     * and it goes with its thing when the thing is deleted.
     */
    WAITING
}
