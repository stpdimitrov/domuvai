-- REG-08. Rule: PM-BOOK-009 — a declaration a resident files online lands pending, for the manager's approval (#890).
-- Whether it awaits approval is said when it is filed, and never changes: a declaration the manager or the board file
-- or record is entered as filed (false, as every declaration before this column was).
ALTER TABLE registry.book_declaration ADD COLUMN awaits_approval boolean NOT NULL DEFAULT false;
ALTER TABLE registry.book_declaration ADD CONSTRAINT book_declaration_of_its_entrance UNIQUE (id, entrance_id);

-- Rule: PM-SEC-004 — the manager's or the board's answer to a pending declaration: approved or rejected, with a reason,
-- by whom and when. A row of its own, never an edit of the filed one; a declaration is decided once, in its own entrance.
-- Append-only, as registry.owner_user_rights is: an UPDATE or a DELETE changes nothing, a TRUNCATE is refused.
CREATE TABLE registry.book_declaration_decision (
  id              uuid PRIMARY KEY,
  entrance_id     uuid NOT NULL REFERENCES registry.entrance(id),
  declaration_id  uuid NOT NULL UNIQUE,
  outcome         text NOT NULL CHECK (outcome IN ('APPROVED','REJECTED')),
  reason          text NOT NULL CHECK (reason ~ '\S' AND char_length(reason) <= 500),
  decided_on      date NOT NULL,
  decided_at      timestamptz NOT NULL,
  decided_by      uuid NOT NULL REFERENCES registry.party(id),
  CONSTRAINT book_declaration_decision_of_its_entrance
    FOREIGN KEY (declaration_id, entrance_id) REFERENCES registry.book_declaration (id, entrance_id)
);
CREATE INDEX book_declaration_decision_entrance ON registry.book_declaration_decision (entrance_id);

CREATE RULE book_declaration_decision_no_update AS ON UPDATE TO registry.book_declaration_decision DO INSTEAD NOTHING;
CREATE RULE book_declaration_decision_no_delete AS ON DELETE TO registry.book_declaration_decision DO INSTEAD NOTHING;
CREATE FUNCTION registry.book_declaration_decision_keeps_its_entries() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'the answers to declarations for the book are not emptied' USING ERRCODE = 'check_violation';
END $$;
CREATE TRIGGER book_declaration_decision_no_truncate BEFORE TRUNCATE ON registry.book_declaration_decision
  FOR EACH STATEMENT EXECUTE FUNCTION registry.book_declaration_decision_keeps_its_entries();

-- Rule: PM-BOOK-007 — the list of an entrance's declarations is a read of the book: entered as DECLARATIONS_LIST.
ALTER TABLE registry.book_access DROP CONSTRAINT book_access_kind_check;
ALTER TABLE registry.book_access ADD CONSTRAINT book_access_kind_check
  CHECK (kind IN ('BOOK_READ','LOG_EXPORT','OWNERS_LIST','OVERDUE_LIST','RETENTION','PARTY_NAMES','HEADCOUNT_READ','HOUSEHOLD_CHECK','DISCLOSURE','DECLARATIONS_LIST'));
