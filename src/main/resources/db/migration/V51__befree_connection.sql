-- beFree as a connected app for the assistant, for an administrator's account only.
--
-- beFree is the owner's own finance ledger, a separate server that speaks MCP and is its own
-- OAuth 2.1 authorization server (PKCE, clients that register themselves). An administrator
-- connects it from Connected apps and picks a level, the same three the Google sources have:
-- OFF, READ, or ACT (it may propose changes to the ledger, which wait in agent_approvals for a
-- yes like everything else that leaves Beyou).
--
-- befree_connections: one row per Beyou account, which holds both the connection and the trip
-- that makes it.
--   client_id            the client this server registered at beFree for the trip that made
--                        the connection. beFree asks for it again with every refresh. Null
--                        while the row only holds a trip that is not finished
--   refresh_token_enc    beFree's refresh token under AES-256-GCM (TokenCipher). Null until the
--                        trip is finished. beFree rotates it on every use, so this column is
--                        rewritten each time an access token is fetched
--   write_granted        what the person allowed on beFree's own consent screen. ACT needs it
--   needs_reconnect      beFree refused the stored grant; the row stays so the page can say so
--   pending_*            the trip in progress: the client registered for it, the SHA-256 of the
--                        OAuth state, the PKCE verifier (encrypted, it is a secret until the
--                        code is traded), the level asked for, and when the trip stops being
--                        accepted. Kept apart from client_id so a trip that is given up half
--                        way leaves the connection that already works alone
-- No ledger entry is ever stored here: what the assistant reads lives for one tool call.
--
-- A separate table, and connected_accounts left alone: that one is shaped for Google (an
-- address, scopes, a level per Google source) and every reader of it assumes one Google row.
--
-- agent_approvals.kind gains BEFREE_ACTION: one call to one of beFree's tools that change the
-- ledger, with its arguments in detail. Mirrors ApprovalKind; adding a value in Java without
-- adding it here makes every insert of the new kind fail.
--
-- ON DELETE CASCADE from users, like the V50 tables. The deletion test seeds a row.
--
-- SET LOCAL, not SET: see V13 and every migration since. Flyway has no datasource of its own,
-- so a session-scoped SET would ride back into the pool serving live requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

CREATE TABLE IF NOT EXISTS befree_connections (
    user_id uuid NOT NULL,
    -- squawk-ignore prefer-text-field
    client_id varchar(160),
    -- squawk-ignore prefer-text-field
    level varchar(8) NOT NULL,
    write_granted boolean NOT NULL DEFAULT false,
    refresh_token_enc text,
    needs_reconnect boolean NOT NULL DEFAULT false,
    -- squawk-ignore prefer-text-field
    pending_client_id varchar(160),
    -- squawk-ignore prefer-text-field
    pending_state_hash varchar(64),
    pending_verifier_enc text,
    -- squawk-ignore prefer-text-field
    pending_level varchar(8),
    pending_expires_at timestamptz,
    connected_at timestamptz,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT befree_connections_pkey PRIMARY KEY (user_id),
    CONSTRAINT befree_connections_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT befree_connections_level_check CHECK (level IN ('OFF', 'READ', 'ACT')),
    CONSTRAINT befree_connections_pending_level_check
        CHECK (pending_level IS NULL OR pending_level IN ('READ', 'ACT'))
);

-- Widened the way V49 widened its CHECKs: drop and add inside this migration's one
-- transaction, NOT VALID then VALIDATE so the scan runs under the weaker lock. The new list
-- holds every value the old one did.
-- squawk-ignore ban-drop-constraint
ALTER TABLE agent_approvals DROP CONSTRAINT IF EXISTS agent_approvals_kind_check;
ALTER TABLE agent_approvals ADD CONSTRAINT agent_approvals_kind_check
    CHECK (kind IN ('GOOGLE_CALENDAR_EVENT', 'GMAIL_SEND', 'CALENDAR_TASK', 'BEFREE_ACTION')) NOT VALID;
ALTER TABLE agent_approvals VALIDATE CONSTRAINT agent_approvals_kind_check;
