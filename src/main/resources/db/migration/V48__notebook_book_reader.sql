-- The book reader in the study notebook.
--
-- Until now a PDF source kept only its text: the file was parsed in memory and thrown away
-- (see V34). The reader needs the file itself, so a PDF uploaded from here on is stored on the
-- uploads volume at {upload-dir}/notebook-books/{user_id}/{source_id}.pdf, a path built from
-- UUIDs only. The row records that it has one: file_size is null on every source written before
-- this, and on links and pasted text, and "has a stored file" means exactly file_size IS NOT NULL.
-- The bytes do not cascade with the row. NotebookSourceService deletes a source's file after its
-- delete commits, account deletion purges the user's directory, and a daily sweep removes any
-- file whose row is gone (a page delete cascades its sources in SQL, past the service).
--
-- reading_page is where the person left the book, written on its own by a targeted UPDATE while
-- ingestion may be writing status and progress to the same row from another thread
-- (NotebookSource is @DynamicUpdate, and neither writer loads the other's columns).
--
-- notebook_book_highlights: a marked passage of a book. Anchored on the physical page (1-based,
-- the same numbering as notebook_source_chunks.page_number, so a highlight and a chunk name the
-- same page without conversion) with rectangles relative to the page box, which survive zoom
-- and screen size, plus the quoted text with a little context either side (the W3C text quote
-- selector) for the AI, for search, and to find the passage again if rendering ever changes.
-- rects is JSON in a text column, like every other JSON this schema stores (V34).
--
-- notebook_chat_messages.passage: the selection a question was asked about, as JSON
-- {sourceId, sourceTitle, pageNumber, text}, on USER turns only, so the history can show what a
-- question was about. Null everywhere else.
--
-- Every new row cascades from users, and the highlights from their source, so deleting a source,
-- a page or an account takes them along. The deletion tests seed a highlight and assert it goes.
--
-- SET LOCAL, not SET: see V13/V14/V19/V26/V27/V31/V40/V42/V45/V47. Flyway has no datasource of its
-- own, so a session-scoped SET would ride back into the pool serving live requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

-- Nullable additions with no default: catalogue-only changes, no rewrite, no backfill.
ALTER TABLE notebook_sources ADD COLUMN IF NOT EXISTS file_size bigint;
-- A hex SHA-256 is always 64 characters.
-- squawk-ignore prefer-text-field
ALTER TABLE notebook_sources ADD COLUMN IF NOT EXISTS file_sha256 varchar(64);
-- A page number, bounded by PdfTextExtractor's page cap.
-- squawk-ignore prefer-bigint-over-int
ALTER TABLE notebook_sources ADD COLUMN IF NOT EXISTS reading_page integer;
ALTER TABLE notebook_sources ADD COLUMN IF NOT EXISTS reading_updated_at timestamptz;

ALTER TABLE notebook_chat_messages ADD COLUMN IF NOT EXISTS passage text;

CREATE TABLE IF NOT EXISTS notebook_book_highlights (
    id uuid NOT NULL,
    user_id uuid NOT NULL,
    source_id uuid NOT NULL,
    -- squawk-ignore prefer-bigint-over-int
    page_number integer NOT NULL,
    -- JSON [{x,y,w,h}], each value 0..1 relative to the page box. At most 64 rectangles,
    -- checked by the request DTO.
    rects text NOT NULL,
    -- The caps live in the columns too, so a client that skips the DTO cannot store more.
    -- squawk-ignore prefer-text-field
    quote varchar(4000) NOT NULL,
    -- squawk-ignore prefer-text-field
    prefix varchar(200),
    -- squawk-ignore prefer-text-field
    suffix varchar(200),
    -- Mirrors HighlightColor. Adding a value in Java without adding it here makes every write
    -- of the new colour fail at insert time.
    -- squawk-ignore prefer-text-field
    color varchar(16) NOT NULL,
    -- squawk-ignore prefer-text-field
    note varchar(4000),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    CONSTRAINT notebook_book_highlights_pkey PRIMARY KEY (id),
    CONSTRAINT notebook_book_highlights_user_fkey FOREIGN KEY (user_id)
        REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT notebook_book_highlights_source_fkey FOREIGN KEY (source_id)
        REFERENCES notebook_sources (id) ON DELETE CASCADE,
    CONSTRAINT notebook_book_highlights_color_check CHECK (color IN ('YELLOW', 'GREEN', 'BLUE', 'PINK')),
    CONSTRAINT notebook_book_highlights_page_check CHECK (page_number >= 1)
);

-- The reader lists a book's highlights in page order, and the 3000-per-book cap counts them.
CREATE INDEX IF NOT EXISTS idx_notebook_book_highlights_source
    ON notebook_book_highlights (source_id, page_number);
-- The export reads one user's highlights, and the account delete cascades through user_id.
CREATE INDEX IF NOT EXISTS idx_notebook_book_highlights_user
    ON notebook_book_highlights (user_id, created_at);
