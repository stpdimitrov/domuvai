-- EVD-01 — a resident's photograph of a defect is a document kind of its own (Rule: PM-MNT-014, PM-DOC-002): typed,
-- never untyped. It is a photograph (Rule: PM-DOC-009): it keeps the moment it was captured, and is an image.
ALTER TABLE evidence.document DROP CONSTRAINT document_kind_is_statutory;
ALTER TABLE evidence.document ADD CONSTRAINT document_kind_is_statutory
  CHECK (kind IN ('PROTOCOL','NOTICE','POSTING_ACT','CONSTATIVE_PROTOCOL','FILING','CERTIFICATE','DEFECT_PHOTO'));
ALTER TABLE evidence.document ADD CONSTRAINT document_defect_photo_is_a_photo
  CHECK (kind <> 'DEFECT_PHOTO' OR (captured_at IS NOT NULL AND media_type LIKE 'image/%'));
