-- Rule: PM-GOV-009 — a refusal to serve on the board, recorded only on the statutory grounds (чл. 20 ЗУЕС): lasting
-- incapacity through illness, or prolonged absence during the year. The party, the day, the protocol that took note
-- of it, and the ground — no other, and none missing. Whether the GA accepts it is the GA's, not this table's.
-- Rule: PM-SEC-004 — who recorded it and when is on the row itself; nobody is named only with sign-in switched off.
CREATE TABLE identity_org.board_service_refusal (
  id            uuid PRIMARY KEY,
  entrance_id   uuid NOT NULL REFERENCES registry.entrance(id),
  party_id      uuid NOT NULL REFERENCES registry.party(id),
  on_day        date NOT NULL,
  protocol_ref  text NOT NULL CHECK (protocol_ref ~ '\S' AND char_length(protocol_ref) <= 500),
  reason        text NOT NULL CONSTRAINT board_service_refusal_statutory_ground CHECK (reason IN ('LASTING_ILLNESS','PROLONGED_ABSENCE')),
  by_issuer     text,
  by_subject    text,
  at            timestamptz NOT NULL,
  CONSTRAINT board_service_refusal_by_is_whole CHECK ((by_issuer IS NULL) = (by_subject IS NULL))
);
CREATE INDEX board_service_refusal_entrance ON identity_org.board_service_refusal (entrance_id, on_day);

-- Added to, never changed and never removed. The database's owner can still drop these guards.
CREATE FUNCTION identity_org.board_service_refusal_is_kept() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'identity_org.board_service_refusal: a refusal is added, and never changed or removed' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER board_service_refusal_kept BEFORE UPDATE OR DELETE ON identity_org.board_service_refusal
  FOR EACH ROW EXECUTE FUNCTION identity_org.board_service_refusal_is_kept();
CREATE TRIGGER board_service_refusal_not_emptied BEFORE TRUNCATE ON identity_org.board_service_refusal
  FOR EACH STATEMENT EXECUTE FUNCTION identity_org.board_service_refusal_is_kept();
