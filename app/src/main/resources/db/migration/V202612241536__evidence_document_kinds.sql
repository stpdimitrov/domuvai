-- EVD-02 — quotes, energy-programme evidence and violation photos are kinds of their own (Rule: PM-DOC-002): typed,
-- never untyped. A violation photo is a photograph (Rule: PM-DOC-009): it keeps the moment it was captured, and is an image.
ALTER TABLE evidence.document DROP CONSTRAINT document_kind_is_statutory;
ALTER TABLE evidence.document ADD CONSTRAINT document_kind_is_statutory
  CHECK (kind IN ('PROTOCOL','NOTICE','POSTING_ACT','CONSTATIVE_PROTOCOL','FILING','CERTIFICATE','DEFECT_PHOTO',
                  'QUOTE','PROGRAMME_EVIDENCE','VIOLATION_PHOTO'));
ALTER TABLE evidence.document ADD CONSTRAINT document_violation_photo_is_a_photo
  CHECK (kind <> 'VIOLATION_PHOTO' OR (captured_at IS NOT NULL AND media_type LIKE 'image/%'));
