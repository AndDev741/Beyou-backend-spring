-- Beyou as an MCP server: outside agents (Claude, ChatGPT, a coding agent) work with a person's
-- Beyou through the tools the in-app assistant has, at /mcp, and sign in through OAuth 2.1.
--
-- mcp_clients: an app that registered itself (RFC 7591). Registering proves nothing and grants
-- nothing: the row only fixes where a one-time code may be sent.
--   client_id      what the app calls itself by on every OAuth call
--   name           what the app says it is. Shown to the person, never trusted
--   redirect_uris  one per line
--   approved_at    the first time anybody said yes to it. Registration is open to everyone, so
--                  rows nobody ever approved are swept after a week, and approved ones are kept:
--                  an app that reuses its client_id would be answered invalid_client otherwise
--
-- mcp_grants: one person's yes to one app. This is the row behind "connected agents"; deleting
-- it is what disconnecting means.
--   write_access   false: only the tools that read are offered
--   outside_apps   whether the app also reaches what the person connected to Beyou (Google
--                  Calendar, Gmail, beFree, Notion). Asked for on its own, never implied
--
-- mcp_tokens: the secrets of a grant. Only the SHA-256 is stored, so a copy of this table signs
-- nobody in.
--   kind           CODE (one use, two minutes), ACCESS (an hour) or REFRESH. Mirrored by
--                  McpToken.Kind; a value added in Java without adding it here fails every insert
--   superseded     a refresh token that was already traded for a newer one. Seeing it again after
--                  its short grace means somebody else holds a copy, and the grant is dropped
--   code_challenge, redirect_uri   codes only: the PKCE challenge and where the code was sent
--
-- ON DELETE CASCADE from users, like the V50 tables. The deletion test seeds a row.
--
-- SET LOCAL, not SET: see V13 and every migration since. Flyway has no datasource of its own,
-- so a session-scoped SET would ride back into the pool serving live requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

CREATE TABLE IF NOT EXISTS mcp_clients (
    id uuid NOT NULL,
    -- squawk-ignore prefer-text-field
    client_id varchar(80) NOT NULL,
    -- squawk-ignore prefer-text-field
    name varchar(80) NOT NULL,
    redirect_uris text NOT NULL,
    created_at timestamptz NOT NULL,
    approved_at timestamptz,
    CONSTRAINT mcp_clients_pkey PRIMARY KEY (id),
    CONSTRAINT mcp_clients_client_id_key UNIQUE (client_id)
);

CREATE TABLE IF NOT EXISTS mcp_grants (
    id uuid NOT NULL,
    client_id uuid NOT NULL,
    user_id uuid NOT NULL,
    write_access boolean NOT NULL,
    outside_apps boolean NOT NULL,
    created_at timestamptz NOT NULL,
    last_used_at timestamptz,
    CONSTRAINT mcp_grants_pkey PRIMARY KEY (id),
    CONSTRAINT mcp_grants_client_fkey FOREIGN KEY (client_id)
        REFERENCES mcp_clients (id) ON DELETE CASCADE,
    CONSTRAINT mcp_grants_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS mcp_grants_user_idx ON mcp_grants (user_id, created_at);
CREATE INDEX IF NOT EXISTS mcp_grants_client_idx ON mcp_grants (client_id);

CREATE TABLE IF NOT EXISTS mcp_tokens (
    id uuid NOT NULL,
    grant_id uuid NOT NULL,
    -- squawk-ignore prefer-text-field
    kind varchar(8) NOT NULL,
    -- squawk-ignore prefer-text-field
    token_hash varchar(64) NOT NULL,
    expires_at timestamptz NOT NULL,
    superseded boolean NOT NULL DEFAULT false,
    -- squawk-ignore prefer-text-field
    code_challenge varchar(128),
    redirect_uri text,
    CONSTRAINT mcp_tokens_pkey PRIMARY KEY (id),
    CONSTRAINT mcp_tokens_grant_fkey FOREIGN KEY (grant_id)
        REFERENCES mcp_grants (id) ON DELETE CASCADE,
    CONSTRAINT mcp_tokens_hash_key UNIQUE (token_hash),
    CONSTRAINT mcp_tokens_kind_check CHECK (kind IN ('CODE', 'ACCESS', 'REFRESH'))
);

CREATE INDEX IF NOT EXISTS mcp_tokens_grant_idx ON mcp_tokens (grant_id);
CREATE INDEX IF NOT EXISTS mcp_tokens_expires_idx ON mcp_tokens (expires_at);
