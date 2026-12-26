-- CNS-04 — the recommended answers of 2026-12-24 (11.1–11.3), not confirmed by counsel.
-- Rule: PM-MNT-007 — a lift states the day it entered service: its first periodic inspection is owed the law's months after.
-- Rule: PM-MNT-007, PM-MNT-008 — an inspection is the periodic one (a fire installation's servicing) or the routine check
--   between them: a lift's function check, the fire extinguishers' check.
-- Rule: PM-MNT-009 — a heating appliance is its own type, checked before each heating season.
ALTER TABLE maintenance.asset ADD COLUMN entered_service_on date;
ALTER TABLE maintenance.asset DROP CONSTRAINT asset_asset_type_check;
ALTER TABLE maintenance.asset ADD CONSTRAINT asset_asset_type_check
  CHECK (asset_type IN ('LIFT', 'BOILER', 'HEATING_APPLIANCE', 'GAS', 'ELECTRICAL', 'WATER', 'FIRE_SAFETY', 'OTHER'));
ALTER TABLE maintenance.asset_inspection ADD COLUMN kind text NOT NULL DEFAULT 'PERIODIC' CHECK (kind IN ('PERIODIC', 'CHECK'));
