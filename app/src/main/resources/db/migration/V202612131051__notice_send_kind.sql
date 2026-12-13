-- PMC-18a. Rules: PM-PMC-018, PM-SYS-007 — every notice the assembly posts has a delivery record: the electronic sends
-- recorded beside the assembly's notice (GA-08) are recorded beside the protocol's posting (PM-GA-020) — a sitting's, or
-- a paper decision's — too. A send names the kind of notice and exactly the one posting act it accompanies; a paper
-- decision's names no assembly. Rows already kept are the assembly's notice. Still append-only: the rules and the
-- trigger on assembly.notice_send stand.
ALTER TABLE assembly.notice_send ADD COLUMN notice_kind text NOT NULL DEFAULT 'NOTICE'
  CHECK (notice_kind IN ('NOTICE', 'PROTOCOL', 'PAPER_PROTOCOL'));
ALTER TABLE assembly.notice_send ADD COLUMN protocol_posting_id uuid REFERENCES assembly.protocol_posting(id);
ALTER TABLE assembly.notice_send ADD COLUMN paper_protocol_posting_id uuid REFERENCES assembly.paper_protocol_posting(id);
ALTER TABLE assembly.notice_send ALTER COLUMN assembly_id DROP NOT NULL;
ALTER TABLE assembly.notice_send ALTER COLUMN notice_posting_id DROP NOT NULL;
ALTER TABLE assembly.notice_send ADD CONSTRAINT notice_send_names_its_posting CHECK (
     (notice_kind = 'NOTICE' AND assembly_id IS NOT NULL AND notice_posting_id IS NOT NULL
        AND protocol_posting_id IS NULL AND paper_protocol_posting_id IS NULL)
  OR (notice_kind = 'PROTOCOL' AND assembly_id IS NOT NULL AND protocol_posting_id IS NOT NULL
        AND notice_posting_id IS NULL AND paper_protocol_posting_id IS NULL)
  OR (notice_kind = 'PAPER_PROTOCOL' AND assembly_id IS NULL AND paper_protocol_posting_id IS NOT NULL
        AND notice_posting_id IS NULL AND protocol_posting_id IS NULL));
CREATE INDEX notice_send_by_protocol_posting ON assembly.notice_send (protocol_posting_id);
CREATE INDEX notice_send_by_paper_protocol_posting ON assembly.notice_send (paper_protocol_posting_id);
