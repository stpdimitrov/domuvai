-- MNT-16 — a video-surveillance asset of the common parts and what it rests on.
-- Rule: PM-SEC-009 — a camera is registered only with its lawful basis, the general assembly's passed decision (assembly's
--   id — no foreign key into another module's schema), its signage's stored document (evidence's id), and the most days its
--   footage may be kept: the law row in force the day it was registered, by its value, day in force and source. Every
--   other type carries none of it. The platform stores no footage. The table stays append-only under RLS-03.

ALTER TABLE maintenance.asset DROP CONSTRAINT asset_asset_type_check;
ALTER TABLE maintenance.asset ADD CONSTRAINT asset_asset_type_check
  CHECK (asset_type IN ('LIFT', 'BOILER', 'HEATING_APPLIANCE', 'GAS', 'ELECTRICAL', 'WATER', 'FIRE_SAFETY', 'PLAYGROUND', 'GREEN_AREA', 'PARKING', 'CAMERA', 'OTHER'));
ALTER TABLE maintenance.asset ADD COLUMN lawful_basis text CHECK (lawful_basis IS NULL OR (btrim(lawful_basis) <> '' AND char_length(lawful_basis) <= 500));
ALTER TABLE maintenance.asset ADD COLUMN surveillance_decision_id text CHECK (surveillance_decision_id IS NULL OR (btrim(surveillance_decision_id) <> '' AND char_length(surveillance_decision_id) <= 100));
ALTER TABLE maintenance.asset ADD COLUMN signage_document_id uuid;
ALTER TABLE maintenance.asset ADD COLUMN footage_retention_days int CHECK (footage_retention_days IS NULL OR footage_retention_days > 0);
ALTER TABLE maintenance.asset ADD COLUMN footage_retention_from date;
ALTER TABLE maintenance.asset ADD COLUMN footage_retention_source text CHECK (footage_retention_source IS NULL OR btrim(footage_retention_source) <> '');
ALTER TABLE maintenance.asset ADD CONSTRAINT asset_camera_has_its_basis CHECK (
  num_nonnulls(lawful_basis, surveillance_decision_id, signage_document_id, footage_retention_days, footage_retention_from, footage_retention_source)
    = CASE WHEN asset_type = 'CAMERA' THEN 6 ELSE 0 END
);
