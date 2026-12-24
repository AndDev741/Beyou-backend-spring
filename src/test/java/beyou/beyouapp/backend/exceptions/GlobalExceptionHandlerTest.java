package beyou.beyouapp.backend.exceptions;

import beyou.beyouapp.backend.exceptions.security.JwtNotFoundException;
import beyou.beyouapp.backend.exceptions.security.RefreshTokenDontMatchRaw;
import beyou.beyouapp.backend.exceptions.security.RefreshTokenExpiredException;
import beyou.beyouapp.backend.exceptions.security.RefreshTokenNotFoundException;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void handleJwtNotFound_returnsStructuredResponseWith401() {
        ResponseEntity<ApiErrorResponse> response = handler.handleJwtNotFoundException(
                new JwtNotFoundException("No JWT"));

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.JWT_NOT_FOUND.name(), response.getBody().errorKey());
        assertEquals("No JWT", response.getBody().message());
        assertNull(response.getBody().details());
    }

    @Test
    void handleRefreshTokenExpired_returnsStructuredResponseWith401() {
        ResponseEntity<ApiErrorResponse> response = handler.handleRefreshTokenExpiredException(
                new RefreshTokenExpiredException("Expired"));

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.REFRESH_TOKEN_EXPIRED.name(), response.getBody().errorKey());
        assertEquals("Expired", response.getBody().message());
        assertNull(response.getBody().details());
    }

    @Test
    void handleRefreshTokenNotFound_returnsStructuredResponseWith401() {
        ResponseEntity<ApiErrorResponse> response = handler.handleRefreshTokenNotFoundException(
                new RefreshTokenNotFoundException("Not found"));

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.REFRESH_TOKEN_NOT_FOUND.name(), response.getBody().errorKey());
        assertEquals("Not found", response.getBody().message());
        assertNull(response.getBody().details());
    }

    @Test
    void handleRefreshTokenDontMatchRaw_returnsStructuredResponseWith401() {
        ResponseEntity<ApiErrorResponse> response = handler.handleRefreshTokenDontMatchRaw(
                new RefreshTokenDontMatchRaw("Mismatch"));

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.REFRESH_TOKEN_INVALID.name(), response.getBody().errorKey());
        assertEquals("Mismatch", response.getBody().message());
        assertNull(response.getBody().details());
    }

    @Test
    void handleHttpClientErrorException_mapsUnwrappedUpstream4xxToGenericExternalServiceError() {
        ResponseEntity<ApiErrorResponse> response = handler.handleHttpClientErrorException(
                new HttpClientErrorException(HttpStatus.UNAUTHORIZED, "Bad credentials"));

        assertEquals(HttpStatus.BAD_GATEWAY, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.EXTERNAL_SERVICE_ERROR.name(), response.getBody().errorKey());
        assertEquals("An upstream service request failed, try again later",
                response.getBody().message());
        assertNull(response.getBody().details());
    }

    @Test
    void handleBusinessException_docsImportFailed_returnsStructuredResponseWith400() {
        ResponseEntity<ApiErrorResponse> response = handler.handleBusinessException(
                new BusinessException(ErrorKey.DOCS_IMPORT_FAILED,
                        "Could not fetch architecture docs from the source repository"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.DOCS_IMPORT_FAILED.name(), response.getBody().errorKey());
        assertEquals("Could not fetch architecture docs from the source repository",
                response.getBody().message());
        assertNull(response.getBody().details());
    }

    /**
     * The container's multipart cap fires before any controller runs, so the
     * only thing left to tell a photo upload from a feedback attachment is the
     * request path. Both endpoints have their own documented error key and the
     * clients match on it for i18n, so a path-blind handler tells a user
     * uploading a screenshot that their "photo" was rejected.
     */
    @Test
    void handleMaxUploadSize_onFeedbackAttachment_reportsTheFeedbackKey() {
        ResponseEntity<ApiErrorResponse> response = handler.handleMaxUploadSizeExceededException(
                new MaxUploadSizeExceededException(6L * 1024 * 1024),
                requestTo("/feedback/" + UUID.randomUUID() + "/attachments"));

        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.FEEDBACK_ATTACHMENT_TOO_LARGE.name(), response.getBody().errorKey());
        assertEquals("Attachment must be under 5MB", response.getBody().message());
    }

    @Test
    void handleMaxUploadSize_onFeedbackAttachment_reportsTheFeedbackKeyBehindTheContextPath() {
        MockHttpServletRequest request = requestTo(
                "/api/v1/feedback/" + UUID.randomUUID() + "/attachments");
        request.setContextPath("/api/v1");

        ResponseEntity<ApiErrorResponse> response = handler.handleMaxUploadSizeExceededException(
                new MaxUploadSizeExceededException(6L * 1024 * 1024), request);

        assertNotNull(response.getBody());
        assertEquals(ErrorKey.FEEDBACK_ATTACHMENT_TOO_LARGE.name(), response.getBody().errorKey());
    }

    @Test
    void handleMaxUploadSize_onProfilePhoto_stillReportsThePhotoKey() {
        ResponseEntity<ApiErrorResponse> response = handler.handleMaxUploadSizeExceededException(
                new MaxUploadSizeExceededException(6L * 1024 * 1024), requestTo("/user/photo"));

        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.PHOTO_UPLOAD_TOO_LARGE.name(), response.getBody().errorKey());
        assertEquals("Photo must be under 5MB", response.getBody().message());
    }

    @Test
    void handleMaxUploadSize_onAnUnrelatedPath_fallsBackToThePhotoKey() {
        ResponseEntity<ApiErrorResponse> response = handler.handleMaxUploadSizeExceededException(
                new MaxUploadSizeExceededException(6L * 1024 * 1024), requestTo("/something/else"));

        assertNotNull(response.getBody());
        assertEquals(ErrorKey.PHOTO_UPLOAD_TOO_LARGE.name(), response.getBody().errorKey());
    }

    private static MockHttpServletRequest requestTo(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        request.setRequestURI(uri);
        return request;
    }

    /**
     * The calendar's not-found is a 404, and it is the only one: the older domains' not-found
     * keys keep their 400, because the clients were written against it.
     */
    @Test
    void handleBusinessException_calendarTaskNotFound_is404AndOlderNotFoundKeysStay400() {
        ResponseEntity<ApiErrorResponse> calendar = handler.handleBusinessException(
                new BusinessException(ErrorKey.CALENDAR_TASK_NOT_FOUND, "Calendar task not found"));

        assertEquals(HttpStatus.NOT_FOUND, calendar.getStatusCode());
        assertNotNull(calendar.getBody());
        assertEquals(ErrorKey.CALENDAR_TASK_NOT_FOUND.name(), calendar.getBody().errorKey());

        assertEquals(HttpStatus.BAD_REQUEST, handler.handleBusinessException(
                new BusinessException(ErrorKey.GOAL_NOT_FOUND, "Goal not found")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, handler.handleBusinessException(
                new BusinessException(ErrorKey.CALENDAR_RANGE_INVALID, "'to' is before 'from'")).getStatusCode());
    }

    @Test
    void handleBusinessException_quickNoteKeys_are404And409AndOlderLimitKeysStay400() {
        assertEquals(HttpStatus.NOT_FOUND, handler.handleBusinessException(
                new BusinessException(ErrorKey.QUICK_NOTE_NOT_FOUND, "Quick note not found")).getStatusCode());

        ResponseEntity<ApiErrorResponse> full = handler.handleBusinessException(
                new BusinessException(ErrorKey.QUICK_NOTE_LIMIT_REACHED, "The board is full"));
        assertEquals(HttpStatus.CONFLICT, full.getStatusCode());
        assertNotNull(full.getBody());
        assertEquals(ErrorKey.QUICK_NOTE_LIMIT_REACHED.name(), full.getBody().errorKey());

        assertEquals(HttpStatus.CONFLICT, handler.handleBusinessException(
                new BusinessException(ErrorKey.QUICK_NOTE_ALREADY_CONVERTED, "Already a task")).getStatusCode());

        // The conflict set is opt-in: the older domains' limit keys keep the 400 their clients read.
        assertEquals(HttpStatus.BAD_REQUEST, handler.handleBusinessException(
                new BusinessException(ErrorKey.NOTEBOOK_SOURCE_LIMIT_REACHED, "Too many sources")).getStatusCode());
    }

    /** A review that is not the caller's reads as one that does not exist; an older one is a conflict. */
    @Test
    void handleBusinessException_weeklyReviewKeys_are404And409() {
        ResponseEntity<ApiErrorResponse> missing = handler.handleBusinessException(
                new BusinessException(ErrorKey.SECOND_BRAIN_REVIEW_NOT_FOUND, "Weekly review not found"));
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertNotNull(missing.getBody());
        assertEquals("SECOND_BRAIN_REVIEW_NOT_FOUND", missing.getBody().errorKey());

        ResponseEntity<ApiErrorResponse> closed = handler.handleBusinessException(
                new BusinessException(ErrorKey.SECOND_BRAIN_REVIEW_CLOSED, "A newer review exists"));
        assertEquals(HttpStatus.CONFLICT, closed.getStatusCode());
        assertNotNull(closed.getBody());
        assertEquals("SECOND_BRAIN_REVIEW_CLOSED", closed.getBody().errorKey());
    }

    @Test
    void handleBusinessException_googleOAuthFailed_returnsStructuredResponseWith400() {
        ResponseEntity<ApiErrorResponse> response = handler.handleBusinessException(
                new BusinessException(ErrorKey.GOOGLE_OAUTH_FAILED, "Error trying login with Google, try again"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.GOOGLE_OAUTH_FAILED.name(), response.getBody().errorKey());
        assertEquals("Error trying login with Google, try again", response.getBody().message());
        assertNull(response.getBody().details());
    }

    @Test
    void handleDataIntegrityViolation_isANeutralConflictNotAHabitCheck() {
        // The prod case: a micro-task added twice at once, which used to come back telling the
        // user they had already checked something that day.
        ResponseEntity<ApiErrorResponse> response = handler.handleDataIntegrityViolationException(
                new DataIntegrityViolationException(
                        "duplicate key value violates unique constraint \"focus_micro_tasks_unique_per_item\""));

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals(ErrorKey.DATA_CONFLICT.name(), response.getBody().errorKey());
        assertFalse(response.getBody().message().toLowerCase().contains("checked"));
        assertNull(response.getBody().details());
    }

    /** The rejected value is the person's own text, so the log names the field and not the value. */
    @Test
    void handleMethodArgumentNotValid_logsTheFieldAndNeverTheValue() throws Exception {
        BeanPropertyBindingResult result = new BeanPropertyBindingResult(new Object(), "request");
        result.addError(new FieldError("request", "description", "my private text", false, null, null,
                "size must be between 0 and 600"));
        MethodParameter parameter = new MethodParameter(String.class.getMethod("concat", String.class), 0);
        Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ResponseEntity<ApiErrorResponse> response = handler.handleMethodArgumentNotValidException(
                    new MethodArgumentNotValidException(parameter, result));

            assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
            assertEquals(1, appender.list.size());
            String line = appender.list.get(0).getFormattedMessage();
            assertTrue(line.contains("concat"), line);
            assertTrue(line.contains("description=size must be between 0 and 600"), line);
            assertFalse(line.contains("my private text"), line);
        } finally {
            logger.detachAppender(appender);
        }
    }
}
