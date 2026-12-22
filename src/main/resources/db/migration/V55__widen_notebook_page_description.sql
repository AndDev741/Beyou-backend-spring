-- Widen notebook_pages.description from 512 to 600 characters.
--
-- "New topic with AI" lets the person write up to 600 characters on why they are studying
-- (RoadmapDraftRequestDTO.why), and creating the topic stores that same text as its
-- description. Anything between 513 and 600 was drafted by the model and then refused on Create.
-- NotebookPage.MAX_DESCRIPTION_LENGTH is the same number and the DTOs read it from there.
--
-- Raising a varchar limit is a catalog-only change: no table rewrite, no scan, no index rebuild
-- (the column has no index).
--
-- SET LOCAL, not SET: Flyway has no datasource of its own, so a session-scoped SET would ride
-- back into the pool serving live requests.
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

-- squawk-ignore prefer-robust-stmts, changing-column-type, prefer-text-field
ALTER TABLE notebook_pages ALTER COLUMN description TYPE varchar(600);
