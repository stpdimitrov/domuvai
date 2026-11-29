-- Rule: PM-GOV-017 — an entrance's internal rules (правилник за вътрешния ред), in versions: each its text and the
-- SHA-256 of it, the protocol that adopted it (reference and day) and the day it is in force from — until the next
-- version's day. Numbered 1, 2, 3 … per entrance; the number is taken once, so of two recorded at one moment one is refused.
-- That the days rise with the numbers is the api's to hold: it is the only writer.
CREATE TABLE identity_org.house_rules_version (
  id             uuid PRIMARY KEY,
  entrance_id    uuid NOT NULL REFERENCES registry.entrance(id),
  number         integer NOT NULL CHECK (number >= 1),
  text           text NOT NULL CHECK (text <> '' AND char_length(text) <= 200000),
  text_sha256    text NOT NULL CONSTRAINT house_rules_version_hash CHECK (text_sha256 = encode(sha256(convert_to(text, 'UTF8')), 'hex')),
  protocol_ref   text NOT NULL CHECK (protocol_ref <> '' AND char_length(protocol_ref) <= 500),
  adopted_on     date NOT NULL,
  in_force_from  date NOT NULL,
  recorded_at    timestamptz NOT NULL,
  UNIQUE (entrance_id, number),
  UNIQUE (entrance_id, in_force_from)
);

-- Rule: PM-SEC-004 — every version recorded, and every refused attempt of a signed-in login, with who did it and when.
-- Values are kept, not references. Nobody is named only with sign-in switched off, and a refusal always names a login.
CREATE TABLE identity_org.house_rules_act (
  id             uuid PRIMARY KEY,
  act            text NOT NULL CHECK (act IN ('RECORDED','RECORD_REFUSED')),
  entrance_id    uuid NOT NULL,
  version_id     uuid,
  number         integer,
  text_sha256    text,
  protocol_ref   text,
  adopted_on     date,
  in_force_from  date,
  by_issuer      text,
  by_subject     text,
  rule_id        text NOT NULL CONSTRAINT house_rules_act_rule_id CHECK (rule_id ~ '^PM-[A-Z]+-[0-9]{3}$'),
  at             timestamptz NOT NULL,
  CONSTRAINT house_rules_act_by_is_whole CHECK ((by_issuer IS NULL) = (by_subject IS NULL)),
  CONSTRAINT house_rules_act_refusal_names_its_login CHECK (act <> 'RECORD_REFUSED' OR by_subject IS NOT NULL),
  CONSTRAINT house_rules_act_record_is_whole CHECK (act <> 'RECORDED' OR (version_id IS NOT NULL AND number IS NOT NULL AND text_sha256 IS NOT NULL AND protocol_ref IS NOT NULL AND adopted_on IS NOT NULL AND in_force_from IS NOT NULL))
);
CREATE INDEX house_rules_act_entrance ON identity_org.house_rules_act (entrance_id, at);

-- Added to, never changed and never removed: what was in force on a past day stays answerable, and who recorded it.
-- The database's owner can still drop these guards.
CREATE FUNCTION identity_org.house_rules_are_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'identity_org.%: an entry is added, and never changed or removed', TG_TABLE_NAME USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER house_rules_version_kept BEFORE UPDATE OR DELETE ON identity_org.house_rules_version
  FOR EACH ROW EXECUTE FUNCTION identity_org.house_rules_are_kept();
CREATE TRIGGER house_rules_version_not_emptied BEFORE TRUNCATE ON identity_org.house_rules_version
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.house_rules_are_kept();
CREATE TRIGGER house_rules_act_kept BEFORE UPDATE OR DELETE ON identity_org.house_rules_act
  FOR EACH ROW EXECUTE FUNCTION identity_org.house_rules_are_kept();
CREATE TRIGGER house_rules_act_not_emptied BEFORE TRUNCATE ON identity_org.house_rules_act
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.house_rules_are_kept();
