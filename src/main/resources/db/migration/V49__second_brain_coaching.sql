-- Second Brain, step 3 (insights and coaching): the page looks back over a closed week, names
-- what a person is drifting from, and can reach them away from the page.
--
-- second_brain_weekly_reviews: one closing per account per week. week_start is the Monday, on
-- the account's own calendar. facts holds the week's numbers as they stood when the review was
-- written (routine, goals, areas, mood), so a late retroactive check does not rewrite a week the
-- person already read, plus the value every open goal had then, which the next review reads to
-- say which goals moved. It is JSON in a text column, like every other JSON this schema stores
-- (V34, V48). text is the model's paragraph and stays null for an account that never started
-- the AI side, or when the call failed. intention is what the person said they want from the
-- week after this one. The service keeps at most SecondBrainWeeklyReview.MAX_PER_USER rows per
-- account and deletes the oldest past that.
--
-- The unique key is what makes "one review per week" hold when the page and the daily coach
-- pass write the same week at the same moment: the insert is ON CONFLICT DO NOTHING and the
-- loser reads the winner's row.
--
-- second_brain_questions gains the kind DRIFT (asked about a habit that slipped or a goal that
-- fell behind, tied to its thing like NEW_THING) and the status WAITING (a NEW_THING question
-- written while five were already open: kept in line instead of dropped, and never shown).
--
-- notification_sends gains the two kinds of mail the coach pass sends, and
-- notification_preferences the switch for them. The switch is off by default and a missing row
-- reads as off, the opposite of engagement_email: these mails are opt-in.
--
-- No mood journal text is stored here. A review keeps mood levels as averages and nothing else.
--
-- ON DELETE CASCADE from users, like the V45 and V47 tables: a review has no meaning past the
-- account it describes. The deletion tests seed a row here and assert it is gone.
--
-- SET LOCAL, not SET: see V13/V14/V19/V26/V27/V31/V40/V42/V45/V47/V48. Flyway has no datasource
-- of its own, so a session-scoped SET would ride back into the pool serving live requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

CREATE TABLE IF NOT EXISTS second_brain_weekly_reviews (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    -- The Monday the week began on, by the account's calendar.
    week_start date NOT NULL,
    -- JSON: SecondBrainReviewFacts.
    facts text NOT NULL,
    -- Mirrors SecondBrainWeeklyReview.TEXT_MAX. The cap is in the column so a model that ignores
    -- its prompt cannot store more than the page is built to show.
    -- squawk-ignore prefer-text-field
    text varchar(700),
    -- Mirrors SecondBrainWeeklyReview.INTENTION_MAX. It rides in the assistant's system prompt
    -- on every turn, so the cap is a cap on that cost too.
    -- squawk-ignore prefer-text-field
    intention varchar(200),
    seen_at timestamptz,
    created_at timestamptz NOT NULL,
    CONSTRAINT second_brain_weekly_reviews_pkey PRIMARY KEY (id),
    CONSTRAINT second_brain_weekly_reviews_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE,
    -- Also the index every read uses: one account's reviews, newest week first.
    CONSTRAINT second_brain_weekly_reviews_user_week_key UNIQUE (user_id, week_start)
);

-- Mirrors SecondBrainQuestionKind. Adding a value in Java without adding it here makes every
-- write of the new kind fail at insert time.
--
-- The three CHECKs below are widened, which Postgres can only do by dropping and adding them.
-- Nothing is lost in between: the drop and the add run in this migration's one transaction,
-- and each new list holds every value the old one did. NOT VALID then VALIDATE keeps the
-- ACCESS EXCLUSIVE lock to the catalogue change; the scan runs under a weaker lock.
-- squawk-ignore ban-drop-constraint
ALTER TABLE second_brain_questions DROP CONSTRAINT IF EXISTS second_brain_questions_kind_check;
ALTER TABLE second_brain_questions ADD CONSTRAINT second_brain_questions_kind_check
    CHECK (kind IN ('PROFILE_OBJECTIVES', 'PROFILE_LIKES', 'PROFILE_ABOUT', 'CHECK_IN', 'FOLLOW_UP',
                    'NEW_THING', 'DRIFT')) NOT VALID;
ALTER TABLE second_brain_questions VALIDATE CONSTRAINT second_brain_questions_kind_check;

-- Mirrors SecondBrainQuestionStatus, same warning.
-- squawk-ignore ban-drop-constraint
ALTER TABLE second_brain_questions DROP CONSTRAINT IF EXISTS second_brain_questions_status_check;
ALTER TABLE second_brain_questions ADD CONSTRAINT second_brain_questions_status_check
    CHECK (status IN ('OPEN', 'ANSWERED', 'SKIPPED', 'WAITING')) NOT VALID;
ALTER TABLE second_brain_questions VALIDATE CONSTRAINT second_brain_questions_status_check;

-- Mirrors NudgeKind, same warning: a send of a kind missing here fails on insert, after the
-- mail has already gone out, and the account is then mailed again on the next pass.
-- squawk-ignore ban-drop-constraint
ALTER TABLE notification_sends DROP CONSTRAINT IF EXISTS ck_notification_sends_kind;
ALTER TABLE notification_sends ADD CONSTRAINT ck_notification_sends_kind
    CHECK (kind IN ('XP_RECOVERY_WINDOW', 'STREAK_RECORD_AT_RISK',
                    'SECOND_BRAIN_WEEKLY_REVIEW', 'SECOND_BRAIN_DRIFT')) NOT VALID;
ALTER TABLE notification_sends VALIDATE CONSTRAINT ck_notification_sends_kind;

-- Off by default, and NotificationPreferencesService reads a missing row as off too, so the
-- default here and there have to agree. A constant DEFAULT on ADD COLUMN is metadata-only from
-- PostgreSQL 11 onwards, so no rewrite of the table.
ALTER TABLE notification_preferences
    ADD COLUMN IF NOT EXISTS second_brain_email boolean NOT NULL DEFAULT false;
