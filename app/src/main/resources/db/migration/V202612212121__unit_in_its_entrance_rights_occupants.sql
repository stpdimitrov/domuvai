-- BUILD-02 (#912) — what is entered for a unit belongs to the entrance the unit lies in (PM-ORG-001, ADR-005), for the
-- two book tables made after AUTH-05d (V202610171639__unit_in_its_entrance): the agreed owner–user rights and the
-- temporary occupants each name a unit and an entrance, and until now only the service's writes kept them together.
-- The database refuses a row whose unit lies in another entrance, as it does for the other five (BookEntriesIT reads
-- the catalogue for every registry table naming both).
ALTER TABLE registry.owner_user_rights
  ADD CONSTRAINT owner_user_rights_unit_in_entrance FOREIGN KEY (unit_id, entrance_id) REFERENCES registry.unit (id, entrance_id);
ALTER TABLE registry.temporary_occupant
  ADD CONSTRAINT temporary_occupant_unit_in_entrance FOREIGN KEY (unit_id, entrance_id) REFERENCES registry.unit (id, entrance_id);
