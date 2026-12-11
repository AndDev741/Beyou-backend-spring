-- The assistant and outside apps: a person connects a Google account, picks how far the
-- assistant may go in Google Calendar and in Gmail, and everything that would leave Beyou waits
-- in a queue for a yes or a no.
--
-- connected_accounts: one outside account per Beyou account per provider. refresh_token_enc is
-- the provider's refresh token under AES-256-GCM (TokenCipher); the plain token is never
-- stored and never leaves the server. granted_scopes is what the provider said it gave, space
-- separated, and the two level columns are what the person chose, which can be less.
-- needs_reconnect is set when the provider refused the stored grant: the row stays so the page
-- can say "connect again" and name the account.
--
-- connection_tickets: the proof that a return from Google belongs to the session that left
-- for it. The value sent as OAuth state is random and only its SHA-256 is stored. A ticket
-- lives fifteen minutes and is deleted when it is used.
--
-- agent_approvals: the queue. detail is JSON in a text column, like every other JSON this
-- schema stores (V34, V48, V49), and its shape follows kind. A row is PENDING until the person
-- decides, DONE or FAILED after a yes, REJECTED after a no, EXPIRED when its moment passed.
-- decided_at is set by the claim that precedes the outside call, so two taps on Approve run
-- the action once. chat_id is the conversation the proposal was made in and carries no foreign
-- key on purpose: deleting a conversation must not delete a decision the person still owes.
--
-- agent_proactive: the switch for the assistant's own pass, and what the pass remembers between
-- runs. mail_seen_until is a timestamp and nothing else: no message id, subject or body is kept.
--
-- ON DELETE CASCADE from users on all four, like the V45, V47 and V49 tables. The deletion
-- tests seed a row in each and assert it is gone.
--
-- SET LOCAL, not SET: see V13/V14/V19/V26/V27/V31/V40/V42/V45/V47/V48/V49. Flyway has no
-- datasource of its own, so a session-scoped SET would ride back into the pool serving live
-- requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

CREATE TABLE IF NOT EXISTS connected_accounts (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    -- Mirrors ConnectionProvider. Adding a value in Java without adding it to the CHECK below
    -- makes every write of the new kind fail.
    -- squawk-ignore prefer-text-field
    provider varchar(20) NOT NULL,
    -- The address of the outside account, shown on the page. 320 is the longest an address can be.
    -- squawk-ignore prefer-text-field
    account_email varchar(320),
    refresh_token_enc text NOT NULL,
    granted_scopes text NOT NULL,
    -- Mirror ConnectionLevel.
    -- squawk-ignore prefer-text-field
    calendar_level varchar(8) NOT NULL,
    -- squawk-ignore prefer-text-field
    gmail_level varchar(8) NOT NULL,
    needs_reconnect boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT connected_accounts_pkey PRIMARY KEY (id),
    CONSTRAINT connected_accounts_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE,
    -- Also the index every read uses.
    CONSTRAINT connected_accounts_user_provider_key UNIQUE (user_id, provider),
    CONSTRAINT connected_accounts_provider_check CHECK (provider IN ('GOOGLE')),
    CONSTRAINT connected_accounts_calendar_level_check CHECK (calendar_level IN ('OFF', 'READ', 'ACT')),
    CONSTRAINT connected_accounts_gmail_level_check CHECK (gmail_level IN ('OFF', 'READ', 'ACT'))
);

CREATE TABLE IF NOT EXISTS connection_tickets (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    -- SHA-256 of the OAuth state, in hex.
    -- squawk-ignore prefer-text-field
    ticket_hash varchar(64) NOT NULL,
    -- Mirrors ConnectionClient.
    -- squawk-ignore prefer-text-field
    client varchar(8) NOT NULL,
    -- The levels the person asked for when they left for the consent screen.
    -- squawk-ignore prefer-text-field
    calendar_level varchar(8) NOT NULL,
    -- squawk-ignore prefer-text-field
    gmail_level varchar(8) NOT NULL,
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL,
    CONSTRAINT connection_tickets_pkey PRIMARY KEY (id),
    CONSTRAINT connection_tickets_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT connection_tickets_hash_key UNIQUE (ticket_hash),
    CONSTRAINT connection_tickets_client_check CHECK (client IN ('WEB', 'MOBILE')),
    CONSTRAINT connection_tickets_calendar_level_check CHECK (calendar_level IN ('OFF', 'READ', 'ACT')),
    CONSTRAINT connection_tickets_gmail_level_check CHECK (gmail_level IN ('OFF', 'READ', 'ACT'))
);

-- A person's tickets are cleared by user when a new one is written.
CREATE INDEX IF NOT EXISTS connection_tickets_user_idx ON connection_tickets (user_id);

CREATE TABLE IF NOT EXISTS agent_approvals (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    -- Mirrors ApprovalKind.
    -- squawk-ignore prefer-text-field
    kind varchar(30) NOT NULL,
    -- Mirrors ApprovalStatus.
    -- squawk-ignore prefer-text-field
    status varchar(12) NOT NULL,
    -- Mirrors AgentApproval.TITLE_MAX.
    -- squawk-ignore prefer-text-field
    title varchar(255) NOT NULL,
    -- JSON whose shape follows kind: ApprovalDetail.
    detail text NOT NULL,
    -- Mirrors AgentApproval.REASON_MAX. Why the assistant proposes this, in its own words.
    -- squawk-ignore prefer-text-field
    reason varchar(500),
    -- Mirrors ApprovalOrigin.
    -- squawk-ignore prefer-text-field
    origin varchar(8) NOT NULL,
    chat_id uuid,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    decided_at timestamptz,
    -- An ErrorKey name, when the action was approved and did not go through.
    -- squawk-ignore prefer-text-field
    error_key varchar(60),
    -- Where the result can be opened: the Google event's page, or a path inside Beyou.
    -- squawk-ignore prefer-text-field
    link varchar(1000),
    CONSTRAINT agent_approvals_pkey PRIMARY KEY (id),
    CONSTRAINT agent_approvals_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT agent_approvals_kind_check CHECK (kind IN ('GOOGLE_CALENDAR_EVENT', 'GMAIL_SEND', 'CALENDAR_TASK')),
    CONSTRAINT agent_approvals_status_check CHECK (status IN ('PENDING', 'DONE', 'REJECTED', 'EXPIRED', 'FAILED')),
    CONSTRAINT agent_approvals_origin_check CHECK (origin IN ('CHAT', 'PASS'))
);

-- One account's queue, pending first and then by age: every read of the table.
CREATE INDEX IF NOT EXISTS agent_approvals_user_status_idx ON agent_approvals (user_id, status, created_at);

CREATE TABLE IF NOT EXISTS agent_proactive (
    user_id uuid NOT NULL,
    enabled boolean NOT NULL DEFAULT false,
    last_run_at timestamptz,
    -- The day, on the account's calendar, the scheduled pass last ran. One scheduled pass a day.
    last_run_day date,
    -- Mail that arrived up to this moment was already looked at.
    mail_seen_until timestamptz,
    -- The conversation the pass writes into. No foreign key: when the person deletes that
    -- conversation the next pass opens a new one.
    updates_chat_id uuid,
    unread boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT agent_proactive_pkey PRIMARY KEY (user_id),
    CONSTRAINT agent_proactive_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE
);
