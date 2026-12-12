-- Notion as a connected app for the assistant, for an administrator's account at first.
--
-- Notion runs a hosted MCP server (mcp.notion.com) that is its own OAuth 2.1 authorization
-- server (PKCE, clients that register themselves). A person connects it from Connected apps,
-- picks a workspace on Notion's screen and a level here, the same three the Google sources and
-- beFree have: OFF, READ, or ACT (the assistant may propose changes in the workspace, which
-- wait in agent_approvals for a yes like everything else that leaves Beyou).
--
-- notion_connections: one row per Beyou account, which holds both the connection and the trip
-- that makes it. The shape of befree_connections (V51) and one column more.
--   client_id            the client the connection's grant belongs to. Notion asks for it again
--                        with every refresh. Null while the row only holds a trip that is not
--                        finished
--   refresh_token_enc    Notion's refresh token under AES-256-GCM (TokenCipher). Null until the
--                        trip is finished. Notion rotates it on every use, so this column is
--                        rewritten each time an access token is fetched
--   write_granted        whether the grant covers changing things. Notion has no read-only
--                        grant, so this is true for every connection; kept so the level rules
--                        read like the other apps'
--   workspace_name       the workspace the person picked, as Notion named it with the first
--                        tokens. Shown on the page so they can tell which one is connected
--   needs_reconnect      Notion refused the stored grant; the row stays so the page can say so
--   pending_*            the trip in progress: the client it was started with, the SHA-256 of
--                        the OAuth state, the PKCE verifier (encrypted, it is a secret until the
--                        code is traded), the level asked for, and when the trip stops being
--                        accepted
-- No page, note or database row of Notion is ever stored here: what the assistant reads lives
-- for one tool call.
--
-- agent_approvals.kind gains NOTION_ACTION: one call to one of Notion's tools that change
-- something, with its arguments in detail. Mirrors ApprovalKind; adding a value in Java without
-- adding it here makes every insert of the new kind fail.
--
-- ON DELETE CASCADE from users, like the V50 and V51 tables. The deletion test seeds a row.
--
-- SET LOCAL, not SET: see V13 and every migration since. Flyway has no datasource of its own,
-- so a session-scoped SET would ride back into the pool serving live requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

CREATE TABLE IF NOT EXISTS notion_connections (
    user_id uuid NOT NULL,
    -- squawk-ignore prefer-text-field
    client_id varchar(160),
    -- squawk-ignore prefer-text-field
    level varchar(8) NOT NULL,
    write_granted boolean NOT NULL DEFAULT false,
    -- squawk-ignore prefer-text-field
    workspace_name varchar(200),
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
    CONSTRAINT notion_connections_pkey PRIMARY KEY (user_id),
    CONSTRAINT notion_connections_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT notion_connections_level_check CHECK (level IN ('OFF', 'READ', 'ACT')),
    CONSTRAINT notion_connections_pending_level_check
        CHECK (pending_level IS NULL OR pending_level IN ('READ', 'ACT'))
);

-- Widened the way V51 widened it: drop and add inside this migration's one transaction,
-- NOT VALID then VALIDATE so the scan runs under the weaker lock. The new list holds every
-- value the old one did.
-- squawk-ignore ban-drop-constraint
ALTER TABLE agent_approvals DROP CONSTRAINT IF EXISTS agent_approvals_kind_check;
ALTER TABLE agent_approvals ADD CONSTRAINT agent_approvals_kind_check
    CHECK (kind IN ('GOOGLE_CALENDAR_EVENT', 'GMAIL_SEND', 'CALENDAR_TASK', 'BEFREE_ACTION', 'NOTION_ACTION')) NOT VALID;
ALTER TABLE agent_approvals VALIDATE CONSTRAINT agent_approvals_kind_check;
