-- MNT-14 — Rule: PM-MNT-008 — a fire-safety asset tracks, besides its servicing and its extinguisher checks, its
--   evacuation signage, its evacuation plan and its escape routes kept clear: each a record with its evidence and the
--   day it is next due. A fire-safety asset may state its building's class of functional fire hazard: a class the law
--   module exempts owes no evacuation plan (the exempt classes are the law's row, never this schema's).
ALTER TABLE maintenance.asset ADD COLUMN fire_class text CHECK (fire_class IS NULL OR asset_type = 'FIRE_SAFETY');
ALTER TABLE maintenance.asset_inspection DROP CONSTRAINT asset_inspection_kind_check;
ALTER TABLE maintenance.asset_inspection ADD CONSTRAINT asset_inspection_kind_check
  CHECK (kind IN ('PERIODIC', 'CHECK', 'SIGNAGE', 'EVACUATION_PLAN', 'ESCAPE_ROUTE'));
