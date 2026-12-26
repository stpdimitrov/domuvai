-- FUND-JNL — a journal's legs belong to one entrance, whatever the scope that writes them (Audit C, 2026-12-25).
-- Rule: PM-PMC-008 — each building's money is held separately; a cross-building journal entry is rejected at the ledger.
-- Rule: PM-FUND-005 — one fund per entrance: no leg of one entrance's journal lands in another's ledger.
--
-- Until now only RLS (V202612200915) stood between a journal and a second entrance, and a SYSTEM scope passes RLS: a
-- journal of +X in A and −X in B balanced (posting_balances) and was stored. There is no journal table — journal_id
-- is the legs' shared key — so the rule is an exclusion constraint on the legs themselves: two legs with one
-- journal_id and different entrance_ids cannot both exist. Unlike a trigger it holds across concurrent transactions.

-- The table is insert-only (PM-VOTE-014): a stored journal that already spans entrances is not rewritten here. It stops
-- the migration, named, for a person to look at. (SYSTEM: under FORCE RLS a non-superuser owner sees no row without it.)
DO $$
DECLARE j uuid;
BEGIN
  PERFORM set_config('app.entrances', 'SYSTEM', true);
  SELECT journal_id INTO j FROM money.posting GROUP BY journal_id HAVING count(DISTINCT entrance_id) > 1 LIMIT 1;
  IF j IS NOT NULL THEN
    RAISE EXCEPTION 'journal % has legs in more than one entrance — resolve it before this migration (PM-PMC-008)', j;
  END IF;
  PERFORM set_config('app.entrances', '', true);
END $$;

ALTER TABLE money.posting ADD CONSTRAINT posting_journal_one_entrance
  EXCLUDE USING gist (journal_id WITH =, entrance_id WITH <>);
