-- IDO-ASSOC — an owners' association's founding agreement is a document kind of its own (Rule: PM-GOV-013, PM-DOC-002):
-- typed, never untyped, generated from the agreement the association record keeps and belonging to it.
ALTER TABLE evidence.document DROP CONSTRAINT document_kind_is_statutory;
ALTER TABLE evidence.document ADD CONSTRAINT document_kind_is_statutory
  CHECK (kind IN ('PROTOCOL','NOTICE','POSTING_ACT','CONSTATIVE_PROTOCOL','FILING','CERTIFICATE','DEFECT_PHOTO','ASSOCIATION_AGREEMENT'));
ALTER TABLE evidence.document ADD CONSTRAINT document_association_agreement_of_its_agreement
  CHECK (kind <> 'ASSOCIATION_AGREEMENT' OR entity_ref LIKE 'association:%');
