package beyou.beyouapp.backend.domain.connections.approval;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * A proposal as the clients show it.
 *
 * @param detail   by kind. {@code GOOGLE_CALENDAR_EVENT}: title, date, start, end, description,
 *                 location ({@code start} and {@code end} are {@code HH:mm}, both null for a whole
 *                 day). {@code GMAIL_SEND}: to (a list), subject, body, replyToMessageId.
 *                 {@code CALENDAR_TASK}: title, date, time, note. {@code BEFREE_ACTION} and
 *                 {@code NOTION_ACTION}: tool (the name of the app's tool), toolTitle, summary,
 *                 arguments (an object, as the tool takes them)
 * @param errorKey an i18n key. On a FAILED proposal, why the action did not go through. On a
 *                 PENDING one, why the last Approve could not run it; it is still waiting
 * @param link     once DONE: the Google event's page, a path inside Beyou, or the Notion page
 *                 a change made or touched when Notion named one. Null for mail and for a
 *                 change in beFree
 */
public record ApprovalDTO(
        UUID id,
        ApprovalKind kind,
        ApprovalStatus status,
        String title,
        Map<String, Object> detail,
        String reason,
        ApprovalOrigin origin,
        Instant createdAt,
        Instant expiresAt,
        Instant decidedAt,
        String errorKey,
        String link) {}
