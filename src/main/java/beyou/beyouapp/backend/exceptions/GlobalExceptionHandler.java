package beyou.beyouapp.backend.exceptions;

import beyou.beyouapp.backend.exceptions.security.JwtNotFoundException;
import beyou.beyouapp.backend.exceptions.security.RefreshTokenDontMatchRaw;
import beyou.beyouapp.backend.exceptions.security.RefreshTokenExpiredException;
import beyou.beyouapp.backend.exceptions.security.RefreshTokenNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import lombok.extern.slf4j.Slf4j;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

@ControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(JwtNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleJwtNotFoundException(JwtNotFoundException ex){
        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.JWT_NOT_FOUND.name(), ex.getMessage(), null);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(response);
    }

    @ExceptionHandler(RefreshTokenExpiredException.class)
    public ResponseEntity<ApiErrorResponse> handleRefreshTokenExpiredException(RefreshTokenExpiredException ex){
        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.REFRESH_TOKEN_EXPIRED.name(), ex.getMessage(), null);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(response);
    }

    @ExceptionHandler(RefreshTokenNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleRefreshTokenNotFoundException(RefreshTokenNotFoundException ex){
        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.REFRESH_TOKEN_NOT_FOUND.name(), ex.getMessage(), null);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(response);
    }

    @ExceptionHandler(RefreshTokenDontMatchRaw.class)
    public ResponseEntity<ApiErrorResponse> handleRefreshTokenDontMatchRaw(RefreshTokenDontMatchRaw ex){
        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.REFRESH_TOKEN_INVALID.name(), ex.getMessage(), null);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(response);
    }

    /**
     * Business errors whose answer is 404 rather than the default 400.
     *
     * <p>Opt-in per key, and short on purpose. Every domain that predates the calendar answers
     * its not-found keys with 400, and the web and mobile clients were written against that, so
     * moving them is a coordinated change of its own. A domain designed after this list existed
     * puts its not-found key here from the start.
     */
    static final Set<ErrorKey> NOT_FOUND_KEYS = EnumSet.of(
            ErrorKey.CALENDAR_TASK_NOT_FOUND,
            ErrorKey.QUICK_NOTE_NOT_FOUND,
            ErrorKey.SECOND_BRAIN_FACT_NOT_FOUND,
            ErrorKey.SECOND_BRAIN_QUESTION_NOT_FOUND,
            ErrorKey.SECOND_BRAIN_NOTE_NOT_FOUND,
            ErrorKey.SECOND_BRAIN_OLD_NOTE_LINE_NOT_FOUND,
            ErrorKey.SECOND_BRAIN_REVIEW_NOT_FOUND,
            // The book reader (V48) is new, so its not-found keys start here. A source id that is
            // someone else's still answers NOTEBOOK_SOURCE_NOT_FOUND with the notebook's 400.
            ErrorKey.NOTEBOOK_HIGHLIGHT_NOT_FOUND,
            ErrorKey.NOTEBOOK_BOOK_FILE_MISSING,
            ErrorKey.APPROVAL_NOT_FOUND,
            ErrorKey.MCP_AGENT_NOT_FOUND);

    /**
     * Business errors whose answer is 409: the request was well formed and the caller's data
     * refused it (a full board, a note that already became a task, a full Second Brain profile,
     * a question that was already closed).
     *
     * <p>Opt-in per key, like {@link #NOT_FOUND_KEYS} and for the same reason. Older limit and
     * conflict keys (the notebook's, the study cycles') answer 400 and their clients match on
     * that. {@code DATA_CONFLICT} answers 409 from its own handler below, not from here.
     */
    static final Set<ErrorKey> CONFLICT_KEYS = EnumSet.of(
            ErrorKey.QUICK_NOTE_LIMIT_REACHED,
            ErrorKey.QUICK_NOTE_ALREADY_CONVERTED,
            ErrorKey.SECOND_BRAIN_FACT_LIMIT_REACHED,
            ErrorKey.SECOND_BRAIN_QUESTION_CLOSED,
            ErrorKey.SECOND_BRAIN_REVIEW_CLOSED,
            ErrorKey.NOTEBOOK_BOOK_QUOTA_REACHED,
            ErrorKey.NOTEBOOK_HIGHLIGHT_LIMIT_REACHED,
            // Archived topics (V54): the topic is in an active cycle, or a cycle names an archived one.
            ErrorKey.NOTEBOOK_TOPIC_IN_CYCLE,
            ErrorKey.NOTEBOOK_TOPIC_ARCHIVED,
            // Outside apps and the approval queue (V50). CONSENT_NEEDED is a conflict between
            // the level asked for and what Google granted; the client resolves it with a trip
            // to the consent screen.
            ErrorKey.CONNECTION_CONSENT_NEEDED,
            ErrorKey.APPROVAL_CLOSED,
            ErrorKey.APPROVAL_EXPIRED,
            ErrorKey.APPROVAL_LIMIT_REACHED);

    /**
     * Business errors whose answer is 403. Only the signed book link: its route has no session,
     * the signature is the whole proof, and a bad or expired one is a refusal, not a bad request.
     * The client asks for a fresh link on 403.
     */
    static final Set<ErrorKey> FORBIDDEN_KEYS = EnumSet.of(ErrorKey.NOTEBOOK_BOOK_LINK_EXPIRED);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiErrorResponse> handleBusinessException(BusinessException ex){
        ApiErrorResponse response = new ApiErrorResponse(ex.getErrorKey().name(), ex.getMessage(), ex.getDetails());
        HttpStatus status;
        if (NOT_FOUND_KEYS.contains(ex.getErrorKey())) {
            status = HttpStatus.NOT_FOUND;
        } else if (CONFLICT_KEYS.contains(ex.getErrorKey())) {
            status = HttpStatus.CONFLICT;
        } else if (FORBIDDEN_KEYS.contains(ex.getErrorKey())) {
            status = HttpStatus.FORBIDDEN;
        } else {
            status = HttpStatus.BAD_REQUEST;
        }
        return ResponseEntity.status(status).body(response);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> handleIllegalArgumentException(IllegalArgumentException ex){
        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.INVALID_REQUEST.name(), ex.getMessage(), null);
        return ResponseEntity.badRequest().body(response);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleMethodArgumentNotValidException(MethodArgumentNotValidException ex){
        Map<String, String> errors = new HashMap<>();

        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            errors.put(error.getField(), error.getDefaultMessage());
        }

        logRejectedFields(ex.getParameter().getExecutable().getName(), errors);
        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.INVALID_REQUEST.name(), "Validation failed", errors);
        return new ResponseEntity<>(response, HttpStatus.BAD_REQUEST);
    }

    /**
     * A rejected request never reaches a controller, so the logging aspects stay silent and this
     * line is the only trace of it. Field names and the rule's message only: the rejected value
     * is the person's own text and must not reach the logs.
     */
    private static void logRejectedFields(String where, Map<String, String> errors) {
        log.warn("[VALIDATION] {} rejected: {}", where, errors);
    }

    @ExceptionHandler(HttpClientErrorException.class)
    public ResponseEntity<ApiErrorResponse> handleHttpClientErrorException(HttpClientErrorException ex){
        log.warn("Upstream HTTP request failed: {} {}", ex.getStatusCode(), ex.getResponseBodyAsString());
        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.EXTERNAL_SERVICE_ERROR.name(),
                "An upstream service request failed, try again later", null);
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(response);
    }

    /**
     * Container-level multipart limit exceeded: larger than any service's own
     * check can report, because the request never reaches a controller.
     *
     * That is also why the path is the only thing left to go on. Three endpoints
     * accept uploads and each publishes its own error key, which the clients
     * match on for i18n: a feedback screenshot rejected as
     * {@code PHOTO_UPLOAD_TOO_LARGE} tells the user their "photo" was too big
     * when they were attaching a screenshot, and no client string exists for
     * the case they are actually in.
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiErrorResponse> handleMaxUploadSizeExceededException(
            MaxUploadSizeExceededException ex, HttpServletRequest request){
        ApiErrorResponse response;
        if (isFeedbackAttachmentUpload(request)) {
            response = new ApiErrorResponse(ErrorKey.FEEDBACK_ATTACHMENT_TOO_LARGE.name(),
                    "Attachment must be under 5MB", null);
        } else if (isNotebookSourceUpload(request)) {
            response = new ApiErrorResponse(ErrorKey.NOTEBOOK_SOURCE_TOO_LARGE.name(),
                    "The PDF must be under 60MB", null);
        } else {
            response = new ApiErrorResponse(ErrorKey.PHOTO_UPLOAD_TOO_LARGE.name(),
                    "Photo must be under 5MB", null);
        }
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(response);
    }

    /**
     * {@code POST /feedback/{feedbackId}/attachments}, with the servlet
     * context-path (e.g. {@code /api/v1}) stripped the same way
     * {@code RateLimitFilter} strips it, so the comparison survives versioning.
     * The profile-photo route and everything else fall through to the photo key.
     */
    private static boolean isFeedbackAttachmentUpload(HttpServletRequest request){
        String path = pathOf(request);
        return path != null && path.startsWith("/feedback/") && path.endsWith("/attachments");
    }

    /**
     * The study notebook's two PDF uploads: {@code POST /notebook/pages/{pageId}/sources/pdf}
     * (a new source) and {@code POST /notebook/sources/{sourceId}/file} (the file of an old one).
     */
    private static boolean isNotebookSourceUpload(HttpServletRequest request){
        String path = pathOf(request);
        return path != null && ((path.startsWith("/notebook/pages/") && path.endsWith("/sources/pdf"))
                || (path.startsWith("/notebook/sources/") && path.endsWith("/file")));
    }

    /** The request path with the servlet context-path stripped, or null when there is none. */
    private static String pathOf(HttpServletRequest request){
        if (request == null) {
            return null;
        }
        String uri = request.getRequestURI();
        if (uri == null) {
            return null;
        }
        String contextPath = request.getContextPath();
        return (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;
    }

    /**
     * Bean Validation on a handler method's OWN parameters — the
     * {@code @Min}/{@code @Max} on the admin listing's {@code page} and
     * {@code size}, for instance.
     *
     * This is a different path from {@code @Valid} on a request body, and it
     * surfaces as one of two exceptions depending on how the constraint is
     * evaluated: Spring's AOP method validation (a controller carrying
     * {@code @Validated}) raises {@link ConstraintViolationException}, while
     * Spring MVC's own built-in method validation raises
     * {@link HandlerMethodValidationException}. Neither is a
     * {@code MethodArgumentNotValidException}, so without these handlers a
     * hand-edited query string answers 500 with no {@code errorKey} at all —
     * outside the envelope every client parses.
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConstraintViolationException(ConstraintViolationException ex){
        Map<String, String> errors = new HashMap<>();
        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            errors.put(lastPathNode(violation.getPropertyPath()), violation.getMessage());
        }
        logRejectedFields("request parameters", errors);

        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.INVALID_REQUEST.name(),
                "Validation failed", errors.isEmpty() ? null : errors);
        return ResponseEntity.badRequest().body(response);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiErrorResponse> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex){
        Map<String, String> errors = new HashMap<>();
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            String name = result.getMethodParameter().getParameterName();
            result.getResolvableErrors().forEach(error ->
                    errors.put(name != null ? name : "request", error.getDefaultMessage()));
        }
        logRejectedFields(ex.getMethod().getName(), errors);

        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.INVALID_REQUEST.name(),
                "Validation failed", errors.isEmpty() ? null : errors);
        return ResponseEntity.badRequest().body(response);
    }

    /**
     * A method-validation property path reads {@code listSubmissions.size};
     * clients care about {@code size}.
     */
    private static String lastPathNode(Path propertyPath) {
        String rendered = propertyPath.toString();
        int lastDot = rendered.lastIndexOf('.');
        return lastDot >= 0 && lastDot < rendered.length() - 1 ? rendered.substring(lastDot + 1) : rendered;
    }

    /**
     * The fallback for a constraint violation nobody caught closer to it.
     *
     * <p>Deliberately generic. This used to answer DUPLICATE_CHECK, "this item has already been
     * checked for the given date", written for a habit-check unique constraint that was dropped
     * long ago, so every other collision (a micro-task added twice, a snapshot saved twice) told
     * the user they had checked something. No client ever read that key. A service that expects
     * a particular constraint to fire should catch it and answer with a key of its own; what
     * reaches this handler is by definition the unexpected kind, and the honest thing to say is
     * that the write clashed with data already there.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleDataIntegrityViolationException(DataIntegrityViolationException ex){
        ApiErrorResponse response = new ApiErrorResponse(ErrorKey.DATA_CONFLICT.name(), "The change conflicts with data that already exists", null);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(response);
    }

}
