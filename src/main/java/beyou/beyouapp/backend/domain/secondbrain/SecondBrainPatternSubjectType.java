package beyou.beyouapp.backend.domain.secondbrain;

/**
 * What a pattern is about. Its own enum, apart from {@link SecondBrainSubjectType}: a pattern
 * can be about a task, which a note never is, and never about a goal or a routine.
 */
public enum SecondBrainPatternSubjectType {
    HABIT,
    TASK,
    CATEGORY
}
