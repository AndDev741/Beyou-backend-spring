package beyou.beyouapp.backend.controllers;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import beyou.beyouapp.backend.domain.secondbrain.SecondBrainService;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainSource;
import beyou.beyouapp.backend.domain.secondbrain.SecondBrainWeeklyReview;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainAnswerRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainAnswerResultDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainFactDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainFactRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainInsightDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainIntentionRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainNoteDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainNoteRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainOldNoteRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainOldNoteResultDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainQuestionDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainOverviewDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainSourceDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainSourceToggleRequestDTO;
import beyou.beyouapp.backend.domain.secondbrain.dto.SecondBrainWeeklyReviewDTO;
import beyou.beyouapp.backend.security.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;

/**
 * Second Brain: what Beyou understands about the caller's life, the interview that fills it
 * in, the profile every chat should know, the notes it keeps about the caller's things, the
 * assistant's old hidden note under review, the weekly reviews, and the switches for what it
 * may read.
 *
 * <p>A fact, a question, a note or a weekly review the caller does not own answers 404
 * ({@code SECOND_BRAIN_FACT_NOT_FOUND}, {@code SECOND_BRAIN_QUESTION_NOT_FOUND},
 * {@code SECOND_BRAIN_NOTE_NOT_FOUND}, {@code SECOND_BRAIN_REVIEW_NOT_FOUND}), the same as one
 * that does not exist. A sentence the old note does not hold answers 404
 * {@code SECOND_BRAIN_OLD_NOTE_LINE_NOT_FOUND}. A full profile answers 409
 * {@code SECOND_BRAIN_FACT_LIMIT_REACHED}, a question already answered or skipped 409
 * {@code SECOND_BRAIN_QUESTION_CLOSED}, and an intention set on a review that has a newer one
 * after it 409 {@code SECOND_BRAIN_REVIEW_CLOSED}.
 *
 * <p>Every route is authenticated by the default rule. The four that can call a model (the
 * refill, an answer, the overview refresh, the weekly review write) spend the hourly
 * {@code second-brain:} bucket in {@code RateLimitFilter}; the rest, the notes and the old note
 * included, fall under the generic read and write tiers.
 */
@RestController
// @Validated, or the bounds on the reviews' limit below are decoration: constraints on a
// @RequestParam are only enforced on annotated classes. Same reason XpHistoryController has it.
@Validated
@RequestMapping("/second-brain")
@RequiredArgsConstructor
public class SecondBrainController {

    private final SecondBrainService secondBrainService;
    private final AuthenticatedUser authenticatedUser;

    /** The whole page. Writes nothing. */
    @GetMapping
    public ResponseEntity<SecondBrainOverviewDTO> overview() {
        return ResponseEntity.ok(secondBrainService.overview(authenticatedUser.getAuthenticatedUser()));
    }

    /** Turns one source on or off. Answers all six switches. An unknown source is a 400. */
    @PutMapping("/sources/{source}")
    public ResponseEntity<List<SecondBrainSourceDTO>> setSource(
            @PathVariable String source, @Valid @RequestBody SecondBrainSourceToggleRequestDTO request) {
        return ResponseEntity.ok(secondBrainService.setSource(
                authenticatedUser.getAuthenticatedUser(), SecondBrainSource.fromPath(source), request.enabled()));
    }

    @PostMapping("/facts")
    public ResponseEntity<SecondBrainFactDTO> createFact(@Valid @RequestBody SecondBrainFactRequestDTO request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(secondBrainService.createFact(authenticatedUser.getAuthenticatedUser(), request));
    }

    @PutMapping("/facts/{id}")
    public ResponseEntity<SecondBrainFactDTO> editFact(@PathVariable UUID id, @Valid @RequestBody SecondBrainFactRequestDTO request) {
        return ResponseEntity.ok(secondBrainService.editFact(authenticatedUser.getAuthenticatedUser(), id, request));
    }

    @DeleteMapping("/facts/{id}")
    public ResponseEntity<Void> deleteFact(@PathVariable UUID id) {
        secondBrainService.deleteFact(authenticatedUser.getAuthenticatedUser(), id);
        return ResponseEntity.noContent().build();
    }

    /** Corrects a note's words. The origin stays what it was. */
    @PutMapping("/notes/{id}")
    public ResponseEntity<SecondBrainNoteDTO> editNote(@PathVariable UUID id, @Valid @RequestBody SecondBrainNoteRequestDTO request) {
        return ResponseEntity.ok(secondBrainService.editNote(authenticatedUser.getAuthenticatedUser(), id, request));
    }

    @DeleteMapping("/notes/{id}")
    public ResponseEntity<Void> deleteNote(@PathVariable UUID id) {
        secondBrainService.deleteNote(authenticatedUser.getAuthenticatedUser(), id);
        return ResponseEntity.noContent().build();
    }

    /** Keeps one sentence of the old note as a profile line. 409 with the profile full. */
    @PostMapping("/old-note/keep")
    public ResponseEntity<SecondBrainOldNoteResultDTO> keepOldNoteLine(@Valid @RequestBody SecondBrainOldNoteRequestDTO request) {
        return ResponseEntity.ok(secondBrainService.keepOldNoteLine(authenticatedUser.getAuthenticatedUser(), request));
    }

    @PostMapping("/old-note/discard")
    public ResponseEntity<SecondBrainOldNoteResultDTO> discardOldNoteLine(@Valid @RequestBody SecondBrainOldNoteRequestDTO request) {
        return ResponseEntity.ok(secondBrainService.discardOldNoteLine(authenticatedUser.getAuthenticatedUser(), request));
    }

    /** Deletes what is left of the old note. */
    @DeleteMapping("/old-note")
    public ResponseEntity<Void> deleteOldNote() {
        secondBrainService.deleteOldNote(authenticatedUser.getAuthenticatedUser());
        return ResponseEntity.noContent().build();
    }

    /** Tops the interview up (seeds, the daily check-in, follow-ups) and answers the OPEN questions. */
    @PostMapping("/questions/refill")
    public ResponseEntity<List<SecondBrainQuestionDTO>> refill() {
        return ResponseEntity.ok(secondBrainService.refill(authenticatedUser.getAuthenticatedUser()));
    }

    /** Closes the question with the answer and says which facts and notes it left. */
    @PostMapping("/questions/{id}/answer")
    public ResponseEntity<SecondBrainAnswerResultDTO> answer(
            @PathVariable UUID id, @Valid @RequestBody SecondBrainAnswerRequestDTO request) {
        return ResponseEntity.ok(secondBrainService.answer(authenticatedUser.getAuthenticatedUser(), id, request));
    }

    @PostMapping("/questions/{id}/skip")
    public ResponseEntity<SecondBrainQuestionDTO> skip(@PathVariable UUID id) {
        return ResponseEntity.ok(secondBrainService.skip(authenticatedUser.getAuthenticatedUser(), id));
    }

    /** Writes the overview again. {@code AI_UNAVAILABLE} when no model answers. */
    @PostMapping("/insight/refresh")
    public ResponseEntity<SecondBrainInsightDTO> refreshInsight() {
        return ResponseEntity.ok(secondBrainService.refreshInsight(authenticatedUser.getAuthenticatedUser()));
    }

    /**
     * Turns the AI side of the page off by deleting the overview. Nothing of the page reaches
     * the model again until the caller asks for a first overview. 204 whether or not there was
     * one to delete.
     */
    @DeleteMapping("/insight")
    public ResponseEntity<Void> turnAiOff() {
        secondBrainService.turnAiOff(authenticatedUser.getAuthenticatedUser());
        return ResponseEntity.noContent().build();
    }

    /**
     * Writes the last closed week's review when it is missing, or its paragraph when only that
     * is missing, and answers the week's review. 204 when the week has nothing to say. A model
     * that fails is not an error: the review comes back with {@code text} null.
     */
    @PostMapping("/reviews/write")
    public ResponseEntity<SecondBrainWeeklyReviewDTO> writeReview() {
        return secondBrainService.writeReview(authenticatedUser.getAuthenticatedUser())
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** The stored reviews, newest first. */
    @GetMapping("/reviews")
    public ResponseEntity<List<SecondBrainWeeklyReviewDTO>> reviews(
            @RequestParam(defaultValue = "12") @Min(1) @Max(SecondBrainWeeklyReview.MAX_PER_USER) int limit) {
        return ResponseEntity.ok(secondBrainService.reviews(authenticatedUser.getAuthenticatedUser(), limit));
    }

    /** Records the first time the caller saw the review. Calling it again changes nothing. */
    @PostMapping("/reviews/{id}/seen")
    public ResponseEntity<Void> markReviewSeen(@PathVariable UUID id) {
        secondBrainService.markReviewSeen(authenticatedUser.getAuthenticatedUser(), id);
        return ResponseEntity.noContent().build();
    }

    /**
     * Sets what the caller wants from the week ahead, on the review of the last closed week.
     * Blank clears it. Any other review answers 409: its week ahead is over.
     */
    @PutMapping("/reviews/{id}/intention")
    public ResponseEntity<SecondBrainWeeklyReviewDTO> setReviewIntention(
            @PathVariable UUID id, @Valid @RequestBody SecondBrainIntentionRequestDTO request) {
        return ResponseEntity.ok(secondBrainService.setReviewIntention(
                authenticatedUser.getAuthenticatedUser(), id, request.text()));
    }
}
