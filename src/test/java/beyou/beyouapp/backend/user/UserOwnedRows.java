package beyou.beyouapp.backend.user;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * One row in every table that hangs off a user and that the application's services cannot
 * cheaply reach from a test, written straight with SQL.
 *
 * <p>Exists because the deletion tests used to seed only what existed when they were written.
 * Every table added after that (mood, focus, the whole notebook, federated sign-ins, the
 * briefing, calendar tasks, quick notes, Second Brain and its notes, book highlights) cascades from {@code users} in its migration, and two of those migrations say a
 * deletion test proves it. None did. A cascade nobody exercises is a comment, so both deletion
 * tests now seed a row here per table and check every one is gone.
 *
 * <p>The schema is the source of truth for what "every table" means. {@link #foreignKeysToUsers}
 * reads the live list of foreign keys pointing at {@code users}, and the tests fail when a table
 * appears there that nothing seeds and nothing exempts. That is the point: the next user-owned
 * table fails a test the day it is added, instead of waiting for someone to remember this file.
 *
 * <p>SQL rather than services on purpose. Several of these rows are written by schedulers or by
 * a model's reply in the running app, and the deletion question does not care how a row got
 * there, only that it goes.
 */
public final class UserOwnedRows {

    /**
     * Tables this class writes a row into. A table added to {@link #seed} goes here too, and a
     * user-owned table in neither this set nor a test's own list fails that test.
     */
    public static final Set<String> SEEDED = Set.of(
            "refresh_tokens", "password_reset_tokens", "entity_check_day", "entity_xp_day",
            "routine_snapshot", "notification_preferences", "notification_sends",
            "focus_cycles", "focus_micro_tasks", "federated_identities", "mood_entries",
            "daily_briefing", "notebook_pages", "notebook_board_nodes", "notebook_board_edges",
            "notebook_cards", "notebook_card_reviews", "notebook_sources", "notebook_source_chunks",
            "notebook_study_outputs", "notebook_chat_messages", "notebook_roadmap_drafts",
            "study_cycles", "study_sessions", "calendar_tasks", "quick_notes",
            "second_brain_sources", "second_brain_facts", "second_brain_questions", "second_brain_insights",
            "second_brain_notes", "second_brain_weekly_reviews", "notebook_book_highlights",
            "connected_accounts", "connection_tickets", "agent_approvals", "agent_proactive",
            "befree_connections", "notion_connections", "push_devices",
            "mcp_grants");

    /** The Monday of the seeded weekly review. */
    public static final LocalDate WEEKLY_REVIEW_WEEK = LocalDate.of(2026, 11, 23);

    /**
     * What a review keeps in its {@code facts} column, written the way the server writes it:
     * the numbers the clients read, then the two server-only components.
     */
    private static final String WEEKLY_REVIEW_FACTS = """
            {"routine":{"asked":7,"checked":5,"skipped":1,"percent":83,"previousPercent":null,
              "days":[{"date":"2026-11-23","asked":1,"checked":1,"skipped":0},
                      {"date":"2026-11-24","asked":1,"checked":1,"skipped":0},
                      {"date":"2026-11-25","asked":1,"checked":1,"skipped":0},
                      {"date":"2026-11-26","asked":1,"checked":0,"skipped":1},
                      {"date":"2026-11-27","asked":1,"checked":1,"skipped":0},
                      {"date":"2026-11-28","asked":1,"checked":0,"skipped":0},
                      {"date":"2026-11-29","asked":1,"checked":1,"skipped":0}],
              "slipping":[],"steady":[],"recovered":[],"newlySlipping":[]},
             "goals":{"completed":[{"name":"Run 5k"}],"moved":[],"behind":[]},
             "areas":[],"mood":null,"steadyCount":0,"goalValues":{}}
            """;

    /** What the export assertions need to find again. */
    public record Seeded(UUID topicId, UUID pageId, UUID sectionNodeId, UUID pageNodeId, UUID cardId,
                  UUID itemGroupId, LocalDate day) {
    }

    private UserOwnedRows() {
    }

    /**
     * Writes the rows.
     *
     * @param itemGroupId a habit or task group inside one of this user's routines. Focus rows
     *                    point at one, and a micro-task cannot exist without it
     * @param routineId   a routine of this user's, for the snapshot row
     * @param habitId     a habit of this user's. The notebook topic links to it, so a delete has
     *                    to clear that link before it can drop the habit
     * @param categoryId  a category of this user's, linked the same way
     */
    public static Seeded seed(JdbcTemplate jdbc, UUID userId, UUID itemGroupId, UUID routineId,
                       UUID habitId, UUID categoryId) {
        return seed(jdbc, userId, itemGroupId, routineId, habitId, categoryId, 0);
    }

    /**
     * The same, as the {@code k}-th copy for one account. Several tables allow one row per user
     * per day, so each copy lands on its own day; the query-count test seeds a few of these to
     * see whether the export's cost grows with them.
     */
    public static Seeded seed(JdbcTemplate jdbc, UUID userId, UUID itemGroupId, UUID routineId,
                       UUID habitId, UUID categoryId, int k) {
        Timestamp now = Timestamp.from(Instant.now());
        // Far enough back that no service call in the same test lands on the same day.
        LocalDate day = LocalDate.now(ZoneOffset.UTC).minusDays(400L + k);

        jdbc.update("INSERT INTO refresh_tokens (id, user_id, token_hash, created_at, expires_at) "
                + "VALUES (?, ?, 'seeded-refresh', ?, ?)", UUID.randomUUID(), userId, now, now);
        jdbc.update("INSERT INTO password_reset_tokens (id, user_id, token_hash, created_at, expires_at) "
                + "VALUES (?, ?, 'seeded-reset', ?, ?)", UUID.randomUUID(), userId, now, now);
        jdbc.update("INSERT INTO entity_check_day (id, user_id, owner_type, owner_id, day, outcome) "
                + "VALUES (?, ?, 'USER', ?, ?, 'DONE') ON CONFLICT DO NOTHING",
                UUID.randomUUID(), userId, userId, day);
        jdbc.update("INSERT INTO entity_xp_day (id, user_id, owner_type, owner_id, day, xp) "
                + "VALUES (?, ?, 'USER', ?, ?, 12) ON CONFLICT DO NOTHING",
                UUID.randomUUID(), userId, userId, day);

        UUID snapshotId = UUID.randomUUID();
        jdbc.update("INSERT INTO routine_snapshot (id, user_id, routine_id, snapshot_date, completed, "
                + "routine_name, structure_json) VALUES (?, ?, ?, ?, false, 'Morning', '{}')",
                snapshotId, userId, routineId, day);
        jdbc.update("INSERT INTO snapshot_check (id, snapshot_id, checked, skipped, difficulty, "
                + "importance, xp_generated, item_name, item_type, section_name) "
                + "VALUES (?, ?, true, false, 2, 3, 10, 'Drink water', 'HABIT', 'Wake up')",
                UUID.randomUUID(), snapshotId);

        jdbc.update("INSERT INTO notification_preferences (user_id, engagement_email, unsubscribe_token, "
                + "created_at, updated_at) VALUES (?, false, ?, ?, ?) ON CONFLICT DO NOTHING",
                userId, UUID.randomUUID().toString(), now, now);
        jdbc.update("INSERT INTO notification_sends (id, user_id, kind, sent_on, created_at) "
                + "VALUES (?, ?, 'STREAK_RECORD_AT_RISK', ?, ?)", UUID.randomUUID(), userId, day, now);

        UUID topicId = UUID.randomUUID();
        UUID pageId = UUID.randomUUID();
        jdbc.update("INSERT INTO notebook_pages (id, user_id, kind, title, category_id, habit_id, "
                + "created_at, updated_at) VALUES (?, ?, 'TOPIC', 'Spanish', ?, ?, ?, ?)",
                topicId, userId, categoryId, habitId, now, now);
        jdbc.update("INSERT INTO notebook_pages (id, user_id, kind, parent_id, topic_id, title, "
                + "content_text, created_at, updated_at) "
                + "VALUES (?, ?, 'PAGE', ?, ?, 'Verbs', 'ser and estar are both to be', ?, ?)",
                pageId, userId, topicId, topicId, now, now);

        UUID sectionNodeId = UUID.randomUUID();
        UUID pageNodeId = UUID.randomUUID();
        jdbc.update("INSERT INTO notebook_board_nodes (id, user_id, board_page_id, page_id, kind, label, "
                + "x, y, created_at) VALUES (?, ?, ?, NULL, 'SECTION', 'Grammar', 10, 20, ?)",
                sectionNodeId, userId, topicId, now);
        jdbc.update("INSERT INTO notebook_board_nodes (id, user_id, board_page_id, page_id, kind, "
                + "x, y, created_at) VALUES (?, ?, ?, ?, 'PAGE', 30, 40, ?)",
                pageNodeId, userId, topicId, pageId, now);
        jdbc.update("INSERT INTO notebook_board_edges (id, user_id, board_page_id, source_node_id, "
                + "target_node_id) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), userId, topicId, sectionNodeId, pageNodeId);

        UUID cardId = UUID.randomUUID();
        jdbc.update("INSERT INTO notebook_cards (id, user_id, page_id, front, back, due_on, created_at, "
                + "updated_at) VALUES (?, ?, ?, 'ser', 'to be (for what something is)', ?, ?, ?)",
                cardId, userId, pageId, day, now, now);
        jdbc.update("INSERT INTO notebook_card_reviews (id, user_id, card_id, rating, review_date, "
                + "reviewed_at) VALUES (?, ?, ?, 'GOOD', ?, ?)", UUID.randomUUID(), userId, cardId, day, now);

        UUID sourceId = UUID.randomUUID();
        jdbc.update("INSERT INTO notebook_sources (id, user_id, page_id, kind, title, status, created_at, "
                + "updated_at) VALUES (?, ?, ?, 'TEXT', 'Class notes', 'READY', ?, ?)",
                sourceId, userId, pageId, now, now);
        jdbc.update("INSERT INTO notebook_source_chunks (id, source_id, user_id, ordinal, content) "
                + "VALUES (?, ?, ?, 0, 'the text of the class notes')", UUID.randomUUID(), sourceId, userId);
        // A highlight in a book (V48). Its source here is pasted text, which the service would
        // refuse, but the deletion and export questions only care that the row exists.
        jdbc.update("INSERT INTO notebook_book_highlights (id, user_id, source_id, page_number, rects, quote, "
                + "prefix, suffix, color, note, created_at, updated_at) VALUES (?, ?, ?, 3, "
                + "'[{\"x\":0.1,\"y\":0.2,\"w\":0.5,\"h\":0.03}]', 'estar is for states', 'remember: ', "
                + "' and ser for essence', 'GREEN', 'remember this one', ?, ?)",
                UUID.randomUUID(), userId, sourceId, now, now);
        jdbc.update("INSERT INTO notebook_study_outputs (id, user_id, page_id, kind, title, content, score, "
                + "total, created_at) VALUES (?, ?, ?, 'QUIZ', 'Verbs quiz', '{\"questions\":[]}', 4, 5, ?)",
                UUID.randomUUID(), userId, pageId, now);
        jdbc.update("INSERT INTO notebook_chat_messages (id, user_id, page_id, role, content, created_at) "
                + "VALUES (?, ?, ?, 'USER', 'when do I use estar?', ?)", UUID.randomUUID(), userId, pageId, now);
        // The answer drew a diagram (V41), so the export has one to carry.
        jdbc.update("INSERT INTO notebook_chat_messages (id, user_id, page_id, role, content, diagram, created_at) "
                + "VALUES (?, ?, ?, 'ASSISTANT', 'Estar is for states.', ?, ?)", UUID.randomUUID(), userId, pageId,
                "{\"v\":1,\"kind\":\"MAP\",\"title\":\"Ser or estar\",\"nodes\":[{\"id\":\"n1\",\"label\":\"Ser\","
                        + "\"detail\":null,\"tone\":\"NEUTRAL\"},{\"id\":\"n2\",\"label\":\"Estar\",\"detail\":\"states\","
                        + "\"tone\":\"ACCENT\"}],\"links\":[]}",
                Timestamp.from(now.toInstant().plusSeconds(1)));
        jdbc.update("INSERT INTO notebook_roadmap_drafts (id, user_id, title, status, request, started_at, "
                + "created_at, updated_at) VALUES (?, ?, 'Spanish in a month', 'READY', "
                + "'{\"title\":\"Spanish in a month\"}', ?, ?, ?)",
                UUID.randomUUID(), userId, now, now, now);

        // A study cycle with one of everything under it: the tables below study_cycles point at it
        // rather than at users, so only a row in each proves the cascade reaches them too.
        UUID cycleId = UUID.randomUUID();
        UUID blockId = UUID.randomUUID();
        jdbc.update("INSERT INTO study_cycles (id, user_id, name, default_mode, max_block_minutes, lap_number, "
                + "lap_started_at, position, created_at, updated_at) VALUES (?, ?, 'Concurso', 'GOAL', 90, 2, ?, 1, ?, ?)",
                cycleId, userId, now, now, now);
        jdbc.update("INSERT INTO study_cycle_days (cycle_id, weekday, minutes, start_time) "
                + "VALUES (?, 'MONDAY', 120, '19:00')", cycleId);
        jdbc.update("INSERT INTO study_cycle_topics (id, cycle_id, topic_id, importance, mastery, active, position) "
                + "VALUES (?, ?, ?, 5, 2, true, 1)", UUID.randomUUID(), cycleId, topicId);
        jdbc.update("INSERT INTO study_cycle_blocks (id, cycle_id, position, topic_id, mode, planned_minutes, "
                + "goal_source, page_id, require_quiz, note) VALUES (?, ?, 1, ?, 'GOAL', 70, 'PAGE', ?, false, 'verbs')",
                blockId, cycleId, topicId, pageId);
        jdbc.update("INSERT INTO study_cycle_lap_blocks (id, cycle_id, block_id, lap_number, minutes, target_page_id, "
                + "state, closed_at) VALUES (?, ?, ?, 1, 55, ?, 'UNDERSTOOD', ?)",
                UUID.randomUUID(), cycleId, blockId, pageId, now);
        jdbc.update("INSERT INTO study_cycle_laps (id, cycle_id, number, started_at, closed_at, minutes, "
                + "planned_minutes, understood, turns_used, blocks) VALUES (?, ?, 1, ?, ?, 55, 70, 1, 0, 1)",
                UUID.randomUUID(), cycleId, now, now);
        jdbc.update("INSERT INTO study_sessions (id, user_id, topic_id, page_id, minutes, studied_on, note, "
                + "created_at, cycle_id, lap_number) VALUES (?, ?, ?, ?, 45, ?, 'a book chapter', ?, ?, 1)",
                UUID.randomUUID(), userId, topicId, pageId, day, now, cycleId);

        jdbc.update("INSERT INTO focus_cycles (id, user_id, cycle_date, item_group_id, kind, started_at, "
                + "ended_at, minutes, notebook_page_id) VALUES (?, ?, ?, ?, 'POMODORO', ?, ?, 25, ?)",
                UUID.randomUUID(), userId, day, itemGroupId, now, now, pageId);
        jdbc.update("INSERT INTO focus_micro_tasks (id, user_id, task_date, item_group_id, name, pinned, "
                + "created_at, order_index) VALUES (?, ?, ?, ?, 'fill the bottle', true, ?, 0)",
                UUID.randomUUID(), userId, day, itemGroupId, now);

        jdbc.update("INSERT INTO federated_identities (id, user_id, issuer, subject, email_at_link, "
                + "created_at, last_login_at) VALUES (?, ?, 'https://id.example.test', ?, ?, ?, ?)",
                UUID.randomUUID(), userId, "subject-" + userId + "-" + k, "linked@example.test", now, now);
        jdbc.update("INSERT INTO mood_entries (id, user_id, entry_date, mood, note, created_at, updated_at) "
                + "VALUES (?, ?, ?, 3, 'a seeded day', ?, ?)", UUID.randomUUID(), userId, day, now, now);
        jdbc.update("INSERT INTO daily_briefing (id, user_id, briefing_date, narrative_json, "
                + "narrative_status, seen_at, created_at) VALUES (?, ?, ?, ?, 'READY', ?, ?)",
                UUID.randomUUID(), userId, day,
                "{\"todayLines\":[\"Two habits left.\"],\"yesterdayLines\":[\"A full day.\"]}", now, now);

        jdbc.update("INSERT INTO calendar_tasks (id, user_id, title, note, task_date, task_time, "
                + "advance_minutes, completed_at, xp_awarded, created_at, updated_at) "
                + "VALUES (?, ?, 'Renew the passport', 'bring two photos', ?, '10:00', 60, ?, 10, ?, ?)",
                UUID.randomUUID(), userId, day, now, now, now);

        // One note on the board and one archived that became a task. The task link is a subquery
        // so the row points at a real task when the account has one: the deletions then remove
        // the task before or alongside the user, and only ON DELETE SET NULL (V42) lets that pass.
        jdbc.update("INSERT INTO quick_notes (id, user_id, text, color, x, y, z, created_at, updated_at) "
                + "VALUES (?, ?, 'learn to juggle', 'PINK', 224, 0, 3, ?, ?)",
                UUID.randomUUID(), userId, now, now);
        jdbc.update("INSERT INTO quick_notes (id, user_id, text, color, x, y, z, archived_at, converted_task_id, "
                + "created_at, updated_at) VALUES (?, ?, 'call the plumber', 'YELLOW', -40, 900, 0, ?, "
                + "(SELECT id FROM tasks WHERE user_id = ? ORDER BY id LIMIT 1), ?, ?)",
                UUID.randomUUID(), userId, now, userId, now, now);

        // Second Brain (V45): a switch turned on, a typed fact, an answered question and the
        // overview. The switch and the overview are one row per account, so a later copy for
        // the same account leaves them as they are.
        jdbc.update("INSERT INTO second_brain_sources (user_id, source, enabled, updated_at) "
                + "VALUES (?, 'IDEAS', true, ?) ON CONFLICT DO NOTHING", userId, now);
        jdbc.update("INSERT INTO second_brain_facts (id, user_id, kind, text, origin, created_at, updated_at) "
                + "VALUES (?, ?, 'OBJECTIVE', 'Run a half marathon by June', 'USER', ?, ?)",
                UUID.randomUUID(), userId, now, now);
        jdbc.update("INSERT INTO second_brain_questions (id, user_id, kind, text, status, answer, created_at, "
                + "answered_at) VALUES (?, ?, 'FOLLOW_UP', 'What is the half marathon for?', 'ANSWERED', "
                + "'To prove I can', ?, ?)", UUID.randomUUID(), userId, now, now);
        jdbc.update("INSERT INTO second_brain_insights (user_id, text, verdict, generated_at) "
                + "VALUES (?, 'Your mornings hold.', 'ON_COURSE', ?) ON CONFLICT DO NOTHING", userId, now);
        // Second Brain notes (V47): one on the habit, and one a deleted routine left behind.
        jdbc.update("INSERT INTO second_brain_notes (id, user_id, subject_type, subject_id, subject_name, text, "
                + "origin, created_at, updated_at) VALUES (?, ?, 'HABIT', ?, 'Drink water', "
                + "'Started after a summer of headaches', 'ANSWER', ?, ?)",
                UUID.randomUUID(), userId, habitId, now, now);
        jdbc.update("INSERT INTO second_brain_notes (id, user_id, subject_type, subject_name, former_type, text, "
                + "origin, created_at, updated_at) VALUES (?, ?, 'LOOSE', 'Evening walk', 'ROUTINE', "
                + "'Stopped when the days got short', 'ASSISTANT', ?, ?)",
                UUID.randomUUID(), userId, now, now);

        // Second Brain weekly review (V49): one closed week with its numbers, its paragraph and
        // the intention the person left on it. One per account and week, so a later copy for
        // the same account leaves it as it is. The switch for its mail was turned on.
        jdbc.update("INSERT INTO second_brain_weekly_reviews (id, user_id, week_start, facts, text, intention, "
                + "seen_at, created_at) VALUES (?, ?, ?, ?, 'A steady week.', 'Train on Tuesday instead', ?, ?) "
                + "ON CONFLICT DO NOTHING", UUID.randomUUID(), userId, WEEKLY_REVIEW_WEEK, WEEKLY_REVIEW_FACTS,
                now, now);
        jdbc.update("UPDATE notification_preferences SET second_brain_email = true WHERE user_id = ?", userId);

        // Outside apps (V50): a connected Google account, a connection left half way, something
        // the assistant proposed and is waiting on, and its own check switched on. The account
        // and the switch are one row per person, so a later copy leaves them as they are.
        jdbc.update("INSERT INTO connected_accounts (id, user_id, provider, account_email, refresh_token_enc, "
                + "granted_scopes, calendar_level, gmail_level, needs_reconnect, created_at, updated_at) "
                + "VALUES (?, ?, 'GOOGLE', 'person@example.com', 'v1:not-a-real-token', "
                + "'https://www.googleapis.com/auth/calendar.events', 'ACT', 'OFF', false, ?, ?) "
                + "ON CONFLICT DO NOTHING", UUID.randomUUID(), userId, now, now);
        jdbc.update("INSERT INTO connection_tickets (id, user_id, ticket_hash, client, calendar_level, "
                + "gmail_level, expires_at, created_at) VALUES (?, ?, ?, 'WEB', 'READ', 'OFF', ?, ?)",
                UUID.randomUUID(), userId, UUID.randomUUID().toString(), now, now);
        jdbc.update("INSERT INTO agent_approvals (id, user_id, kind, status, title, detail, reason, origin, "
                + "created_at, expires_at) VALUES (?, ?, 'GOOGLE_CALENDAR_EVENT', 'PENDING', 'Dentist', "
                + "'{\"title\":\"Dentist\",\"date\":\"2026-12-14\",\"start\":\"18:00\",\"end\":\"19:00\"}', "
                + "'You said the check-up is on Monday', 'CHAT', ?, ?)",
                UUID.randomUUID(), userId, now, now);
        jdbc.update("INSERT INTO agent_proactive (user_id, enabled, unread, created_at, updated_at) "
                + "VALUES (?, true, false, ?, ?) ON CONFLICT DO NOTHING", userId, now, now);
        // beFree, connected: one row per person, with a grant that lets the assistant change the ledger.
        jdbc.update("INSERT INTO befree_connections (user_id, client_id, level, write_granted, "
                + "refresh_token_enc, needs_reconnect, connected_at, created_at, updated_at) "
                + "VALUES (?, 'client_seeded', 'ACT', true, 'v1:not-a-real-token', false, ?, ?, ?) "
                + "ON CONFLICT DO NOTHING", userId, now, now, now);
        // Notion, connected to a workspace.
        jdbc.update("INSERT INTO notion_connections (user_id, client_id, level, write_granted, workspace_name, "
                + "refresh_token_enc, needs_reconnect, connected_at, created_at, updated_at) "
                + "VALUES (?, 'client_seeded', 'READ', true, 'Seeded workspace', 'v1:not-a-real-token', false, ?, ?, ?) "
                + "ON CONFLICT DO NOTHING", userId, now, now, now);
        // A phone that asked for the assistant's notifications.
        jdbc.update("INSERT INTO push_devices (id, user_id, token, platform, created_at, last_seen_at) "
                + "VALUES (?, ?, ?, 'ANDROID', ?, ?)", UUID.randomUUID(), userId, "seeded-" + UUID.randomUUID(),
                now, now);
        // An outside agent let in over MCP (V56), with a token. The app itself belongs to nobody.
        UUID agentAppId = UUID.randomUUID();
        UUID agentGrantId = UUID.randomUUID();
        jdbc.update("INSERT INTO mcp_clients (id, client_id, name, redirect_uris, created_at, approved_at) "
                + "VALUES (?, ?, 'Claude', 'https://claude.ai/api/mcp/auth_callback', ?, ?)",
                agentAppId, "seeded-" + agentAppId, now, now);
        jdbc.update("INSERT INTO mcp_grants (id, client_id, user_id, write_access, outside_apps, created_at) "
                + "VALUES (?, ?, ?, true, false, ?)", agentGrantId, agentAppId, userId, now);
        jdbc.update("INSERT INTO mcp_tokens (id, grant_id, kind, token_hash, expires_at) "
                + "VALUES (?, ?, 'REFRESH', ?, ?)", UUID.randomUUID(), agentGrantId,
                UUID.randomUUID().toString().replace("-", ""), now);

        return new Seeded(topicId, pageId, sectionNodeId, pageNodeId, cardId, itemGroupId, day);
    }

    /** A foreign key column that points at {@code users.id}. */
    public record UserForeignKey(String table, String column) {
    }

    /** Every foreign key column pointing at {@code users}, read from the live schema. */
    public static List<UserForeignKey> foreignKeysToUsers(JdbcTemplate jdbc) {
        return new ArrayList<>(jdbc.query("""
                SELECT c.conrelid::regclass::text AS tbl, a.attname AS col
                  FROM pg_constraint c
                  JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY (c.conkey)
                 WHERE c.contype = 'f' AND c.confrelid = 'users'::regclass
                 ORDER BY 1, 2
                """, (rs, n) -> new UserForeignKey(rs.getString("tbl"), rs.getString("col"))));
    }

    /** The tables in that list, deduplicated and sorted so a failure message reads cleanly. */
    public static Set<String> tablesPointingAtUsers(JdbcTemplate jdbc) {
        Set<String> tables = new TreeSet<>();
        foreignKeysToUsers(jdbc).forEach(fk -> tables.add(fk.table()));
        return tables;
    }

    /** Rows in {@code table} whose {@code column} still names this user. */
    public static long rowsFor(JdbcTemplate jdbc, String table, String column, UUID userId) {
        Long rows = jdbc.queryForObject(
                "SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Long.class, userId);
        return rows == null ? 0 : rows;
    }
}
