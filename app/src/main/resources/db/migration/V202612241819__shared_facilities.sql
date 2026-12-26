-- MNT-12 — a shared facility is a cost-sharing agreement held by a custodian entrance, never a second tenant axis
-- (ADR-004 §2, amendment §7 accepted 2026-12-24). entrance_id is the custodian on every row: no site_id, RLS unchanged.
-- Rule: PM-MNT-010 — playgrounds, common green areas and parking are asset types of the register, registered where present.
-- Rule: PM-ORG-010 — the agreement names the participating entrances and their shares, which sum to 100% (a constraint
--   checked at commit); its basis is each assembly's own decision (SEPARATE) or one joint meeting's (JOINT_MEETING), with
--   each entrance's representatives, who was present and how they voted. A repair of a shared part, where the agreement
--   states the entrances are separate condominiums, is never stored on a SEPARATE basis.
ALTER TABLE maintenance.asset DROP CONSTRAINT asset_asset_type_check;
ALTER TABLE maintenance.asset ADD CONSTRAINT asset_asset_type_check
  CHECK (asset_type IN ('LIFT', 'BOILER', 'HEATING_APPLIANCE', 'GAS', 'ELECTRICAL', 'WATER', 'FIRE_SAFETY', 'PLAYGROUND', 'GREEN_AREA', 'PARKING', 'OTHER'));

CREATE TABLE maintenance.shared_facility (
  id           uuid PRIMARY KEY,
  entrance_id  uuid NOT NULL REFERENCES registry.entrance(id),
  asset_id     uuid NOT NULL,
  name         text NOT NULL CHECK (btrim(name) <> '' AND char_length(name) <= 200),
  recorded_at  timestamptz NOT NULL,
  acted_by     uuid REFERENCES registry.party(id),
  UNIQUE (id, entrance_id),
  FOREIGN KEY (asset_id, entrance_id) REFERENCES maintenance.asset (id, entrance_id)
);

CREATE TABLE maintenance.share_agreement (
  id                    uuid PRIMARY KEY,
  facility_id           uuid NOT NULL,
  entrance_id           uuid NOT NULL,
  purpose               text NOT NULL CHECK (purpose IN ('SHARED_PART_REPAIR', 'OTHER')),
  separate_condominiums boolean NOT NULL,
  basis_kind            text NOT NULL CHECK (basis_kind IN ('SEPARATE', 'JOINT_MEETING')),
  meeting_held_on       date,
  majority              text CHECK (majority IS NULL OR char_length(majority) <= 200),
  rule_id               text NOT NULL CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  basis                 text NOT NULL,
  basis_hash            text NOT NULL CHECK (basis_hash ~ '^[0-9a-f]{64}$'),
  law_version           text NOT NULL,
  engine_version        text NOT NULL,
  recorded_at           timestamptz NOT NULL,
  acted_by              uuid REFERENCES registry.party(id),
  UNIQUE (id, entrance_id),
  FOREIGN KEY (facility_id, entrance_id) REFERENCES maintenance.shared_facility (id, entrance_id),
  CHECK ((basis_kind = 'JOINT_MEETING') = (meeting_held_on IS NOT NULL AND majority IS NOT NULL)),
  CONSTRAINT share_agreement_repair_by_joint_meeting CHECK (NOT (purpose = 'SHARED_PART_REPAIR' AND separate_condominiums AND basis_kind = 'SEPARATE'))
);

CREATE TABLE maintenance.share_participant (
  agreement_id            uuid NOT NULL,
  entrance_id             uuid NOT NULL,
  participant_entrance_id uuid NOT NULL REFERENCES registry.entrance(id),
  share_pct               numeric(7,4) NOT NULL CHECK (share_pct > 0 AND share_pct <= 100),
  decision_id             text NOT NULL CHECK (decision_id <> '' AND char_length(decision_id) <= 100),
  PRIMARY KEY (agreement_id, participant_entrance_id),
  FOREIGN KEY (agreement_id, entrance_id) REFERENCES maintenance.share_agreement (id, entrance_id)
);

CREATE TABLE maintenance.joint_meeting_representative (
  agreement_id            uuid NOT NULL,
  entrance_id             uuid NOT NULL,
  participant_entrance_id uuid NOT NULL,
  seq                     int  NOT NULL CHECK (seq >= 1),
  name                    text NOT NULL CHECK (btrim(name) <> '' AND char_length(name) <= 200),
  present                 boolean NOT NULL,
  vote                    text CHECK (vote IN ('FOR', 'AGAINST', 'ABSTAINED')),
  PRIMARY KEY (agreement_id, participant_entrance_id, seq),
  FOREIGN KEY (agreement_id, participant_entrance_id) REFERENCES maintenance.share_participant (agreement_id, participant_entrance_id),
  FOREIGN KEY (agreement_id, entrance_id) REFERENCES maintenance.share_agreement (id, entrance_id),
  CHECK (present = (vote IS NOT NULL))
);

-- A participating entrance's read of the custodian's facility, through the grant the agreement gives it (ADR-004 §4.4).
CREATE TABLE maintenance.shared_facility_disclosure (
  id             uuid PRIMARY KEY,
  entrance_id    uuid NOT NULL,
  facility_id    uuid NOT NULL,
  to_entrance_id uuid NOT NULL REFERENCES registry.entrance(id),
  read_by        uuid REFERENCES registry.party(id),
  read_at        timestamptz NOT NULL,
  FOREIGN KEY (facility_id, entrance_id) REFERENCES maintenance.shared_facility (id, entrance_id)
);

-- Rule: PM-ORG-010 — at commit, every agreement has at least two participants whose shares sum to exactly 100.
CREATE FUNCTION maintenance.shares_sum_to_hundred() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
  agreement uuid := (to_jsonb(NEW) ->> TG_ARGV[0])::uuid;
  total numeric;
  n int;
BEGIN
  SELECT sum(share_pct), count(*) INTO total, n FROM maintenance.share_participant WHERE agreement_id = agreement;
  IF n < 2 OR total IS DISTINCT FROM 100 THEN
    RAISE EXCEPTION 'share agreement % has % participants whose shares sum to %, not 100 (PM-ORG-010)', agreement, n, total;
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER share_agreement_sums AFTER INSERT ON maintenance.share_agreement
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION maintenance.shares_sum_to_hundred('id');
CREATE CONSTRAINT TRIGGER share_participant_sums AFTER INSERT ON maintenance.share_participant
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION maintenance.shares_sum_to_hundred('agreement_id');

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['shared_facility', 'share_agreement', 'share_participant', 'joint_meeting_representative', 'shared_facility_disclosure'] LOOP
    EXECUTE format('GRANT SELECT, INSERT ON maintenance.%I TO domuvai_scoped', t);
    EXECUTE format('REVOKE UPDATE, DELETE ON maintenance.%I FROM domuvai_scoped', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON maintenance.%I FOR EACH ROW EXECUTE FUNCTION maintenance.entries_are_kept()', t || '_kept', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON maintenance.%I FOR EACH STATEMENT EXECUTE FUNCTION maintenance.entries_are_kept()', t || '_not_emptied', t);
    EXECUTE format('ALTER TABLE maintenance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE maintenance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY entrance_scope ON maintenance.%I
                      USING (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())
                      WITH CHECK (entrance_id = ANY (app.scope_entrances()) OR app.scope_is_system())', t);
  END LOOP;
END $$;
