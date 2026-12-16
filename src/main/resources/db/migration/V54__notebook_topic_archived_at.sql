-- Archived notebook topics: put away without deleting.
--
-- A topic ("caderno" to the person) the person is done with for now leaves the notebook's home,
-- the general review queue and Second Brain, and comes back whole when unarchived. Nothing inside
-- it changes: its pages, cards, sources and history stay as they are, and opening it still works.
--
-- A timestamp on the page row, like goals (V33) and quick notes (V42), not a fourth status:
-- `status` is study progress (TO_STUDY, STUDYING, DONE) and a topic can be archived at any of
-- them. Only a TOPIC row is ever stamped; NotebookPageService.setArchived owns that rule and the
-- one that refuses to archive a topic an active study cycle is planning.
--
-- Nullable with no default, so this is a catalog-only change on Postgres 11+: no table rewrite
-- and no scan.
--
-- SET LOCAL, not SET: see V13/V14/V19/V26/V27/V30/V31/V32/V33. Flyway has no datasource of its
-- own, so a session-scoped SET would ride back into the pool serving live requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

ALTER TABLE notebook_pages ADD COLUMN IF NOT EXISTS archived_at timestamptz;
