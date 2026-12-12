-- Phone push for the assistant: the daily note it wrote and the proposals that wait for a yes.
--
-- push_devices: one row per phone that asked for it. The token is what Firebase Cloud
-- Messaging gave that install of the app; the server sends to it and learns from Firebase when
-- it stopped being valid, at which point the row is deleted.
--   token          unique across accounts. The same phone signing in to another account moves
--                  the row to that account instead of leaving the first one a way to reach it
--   platform       ANDROID or IOS. Only Android registers today
--   last_seen_at   the last time the app said the token is still its own. The oldest rows go
--                  first when an account holds more than five
-- A row is the switch: turning the notifications off on a phone deletes its row, so there is
-- no preference column beside it.
--
-- agent_approvals.push_sent_at: when a push that counted this proposal went out. The reminder
-- only counts proposals where it is null, so one proposal causes at most one push.
--
-- ON DELETE CASCADE from users, like the V50 tables. The deletion test seeds a row.
--
-- SET LOCAL, not SET: see V13 and every migration since. Flyway has no datasource of its own,
-- so a session-scoped SET would ride back into the pool serving live requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

CREATE TABLE IF NOT EXISTS push_devices (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    token text NOT NULL,
    -- squawk-ignore prefer-text-field
    platform varchar(8) NOT NULL,
    created_at timestamptz NOT NULL,
    last_seen_at timestamptz NOT NULL,
    CONSTRAINT push_devices_pkey PRIMARY KEY (id),
    CONSTRAINT push_devices_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT push_devices_token_key UNIQUE (token),
    CONSTRAINT push_devices_platform_check CHECK (platform IN ('ANDROID', 'IOS')),
    CONSTRAINT push_devices_token_length_check CHECK (char_length(token) BETWEEN 1 AND 4096)
);

CREATE INDEX IF NOT EXISTS push_devices_user_idx ON push_devices (user_id, last_seen_at);

ALTER TABLE agent_approvals ADD COLUMN IF NOT EXISTS push_sent_at timestamptz;
