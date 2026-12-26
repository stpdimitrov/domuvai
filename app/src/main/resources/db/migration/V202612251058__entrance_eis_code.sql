-- REG-12 — Rule: PM-REG-004 "Each entrance stores its unique EIS identification code once assigned."
-- Until now the code was one column of registry.condominium, the building shared by its entrances: entrance Б's entry
-- overwrote А's, and an entry of the cadastral identifier alone blanked it (audit 2026-12-25 F-3). The code is now the
-- entrance's own, unique across every entrance; registry.condominium_identifier_entry stays its history (PM-SEC-004).
ALTER TABLE registry.entrance ADD COLUMN eis_code text
  CHECK (eis_code ~ '\S' AND eis_code = btrim(eis_code) AND char_length(eis_code) <= 200);
ALTER TABLE registry.entrance ADD CONSTRAINT entrance_eis_code_unique UNIQUE (eis_code);

-- Each entrance takes the newest code it entered itself, as its history holds it; a building's code that no entry
-- names (written before REG-06) goes to the building's only entrance. Where two entrances would hold one code, neither
-- is given it — which of them the code belongs to is not guessed; the history keeps both entries.
WITH entered AS (
  SELECT DISTINCT ON (h.entrance_id) h.entrance_id, h.eis_code
    FROM registry.condominium_identifier_entry h
   WHERE h.eis_code IS NOT NULL
   ORDER BY h.entrance_id, h.entered_at DESC
), only_entrance AS (
  SELECT (array_agg(e.id))[1] AS entrance_id, btrim(c.eis_code) AS eis_code
    FROM registry.condominium c JOIN registry.entrance e ON e.condominium_id = c.id
   WHERE c.eis_code ~ '\S' AND char_length(btrim(c.eis_code)) <= 200
   GROUP BY c.id, c.eis_code
  HAVING count(*) = 1
), placed AS (
  SELECT entrance_id, eis_code FROM entered
  UNION ALL
  SELECT o.entrance_id, o.eis_code FROM only_entrance o WHERE NOT EXISTS (SELECT 1 FROM entered x WHERE x.entrance_id = o.entrance_id)
)
UPDATE registry.entrance e SET eis_code = p.eis_code
  FROM placed p
 WHERE e.id = p.entrance_id
   AND (SELECT count(*) FROM placed q WHERE q.eis_code = p.eis_code) = 1;

COMMENT ON COLUMN registry.condominium.eis_code IS
  'Superseded by registry.entrance.eis_code (REG-12, PM-REG-004): neither read nor written; kept so no code entered before is lost.';
