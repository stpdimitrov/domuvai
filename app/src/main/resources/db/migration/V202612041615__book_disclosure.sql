-- Rule: PM-SEC-003 — the book reaches the Ministry of Interior only through a recorded lawful request: who asked (the
-- body, the officer's name and position), on what legal basis (as the request states it, with its reference and date),
-- for which units (all, or those listed), the Sofia day it was disclosed, and who disclosed it.
-- Rule: PM-SEC-004 — append-only, as registry.book_access is: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
-- The same limit as book_access: the database's owner can still drop these guards, until the application connects as a role of its own.
CREATE TABLE registry.book_disclosure (
  id                 uuid PRIMARY KEY,
  entrance_id        uuid NOT NULL REFERENCES registry.entrance(id),
  requesting_body    text NOT NULL CHECK (requesting_body ~ '\S' AND char_length(requesting_body) <= 500),
  officer_name       text NOT NULL CHECK (officer_name ~ '\S' AND char_length(officer_name) <= 500),
  officer_position   text NOT NULL CHECK (officer_position ~ '\S' AND char_length(officer_position) <= 500),
  legal_basis        text NOT NULL CHECK (legal_basis ~ '\S' AND char_length(legal_basis) <= 500),
  request_reference  text NOT NULL CHECK (request_reference ~ '\S' AND char_length(request_reference) <= 500),
  request_date       date NOT NULL,
  all_units          boolean NOT NULL,
  disclosed_on       date NOT NULL,
  at                 timestamptz NOT NULL,
  actor              uuid NOT NULL REFERENCES registry.party(id),
  login_issuer       text,
  login_subject      text,
  CONSTRAINT book_disclosure_request_precedes_it CHECK (request_date <= disclosed_on)
);
CREATE INDEX book_disclosure_entrance ON registry.book_disclosure (entrance_id, at);

-- The units a disclosure lists, when it does not cover them all. That each is the entrance's own is checked by the application.
CREATE TABLE registry.book_disclosure_unit (
  book_disclosure  uuid NOT NULL REFERENCES registry.book_disclosure(id),
  unit_id          uuid NOT NULL REFERENCES registry.unit(id),
  PRIMARY KEY (book_disclosure, unit_id)
);

CREATE RULE book_disclosure_no_update AS ON UPDATE TO registry.book_disclosure DO INSTEAD NOTHING;
CREATE RULE book_disclosure_no_delete AS ON DELETE TO registry.book_disclosure DO INSTEAD NOTHING;
CREATE RULE book_disclosure_unit_no_update AS ON UPDATE TO registry.book_disclosure_unit DO INSTEAD NOTHING;
CREATE RULE book_disclosure_unit_no_delete AS ON DELETE TO registry.book_disclosure_unit DO INSTEAD NOTHING;
CREATE FUNCTION registry.book_disclosure_keeps_its_records() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the record of the book disclosed to the Ministry of Interior is not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER book_disclosure_no_truncate BEFORE TRUNCATE ON registry.book_disclosure
  FOR EACH STATEMENT EXECUTE FUNCTION registry.book_disclosure_keeps_its_records();
CREATE TRIGGER book_disclosure_unit_no_truncate BEFORE TRUNCATE ON registry.book_disclosure_unit
  FOR EACH STATEMENT EXECUTE FUNCTION registry.book_disclosure_keeps_its_records();

-- Rule: PM-BOOK-007 — the extract is an access to the book: entered as DISCLOSURE, dated the day it was disclosed.
ALTER TABLE registry.book_access DROP CONSTRAINT book_access_kind_check;
ALTER TABLE registry.book_access ADD CONSTRAINT book_access_kind_check
  CHECK (kind IN ('BOOK_READ','LOG_EXPORT','OWNERS_LIST','OVERDUE_LIST','RETENTION','PARTY_NAMES','HEADCOUNT_READ','HOUSEHOLD_CHECK','DISCLOSURE'));
