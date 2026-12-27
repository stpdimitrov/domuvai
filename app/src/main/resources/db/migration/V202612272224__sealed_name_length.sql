-- CMP-SEALGATE (#1347) — Rule: PM-SEC-010, PM-SEC-005. V202612272142 left new writes of these two names with no length
-- backstop: the plaintext columns' checks (not blank, at most 200 and 500 characters) do not see a sealed value. A sealed
-- value is the format byte, the key's version (4 bytes), the nonce (12) and the tag (16) — 33 bytes, `FieldCipher` — plus
-- the UTF-8 plaintext. So 34 bytes is the shortest of a non-empty name (that a name is only spaces cannot be seen in
-- ciphertext), and the old limit at 4 bytes a character is the longest: 4 × 200 + 33 = 833, 4 × 500 + 33 = 2033.
ALTER TABLE registry.temporary_occupant
  ADD CONSTRAINT temporary_occupant_display_name_sealed_length CHECK (octet_length(display_name_sealed) BETWEEN 34 AND 833);
ALTER TABLE registry.book_disclosure
  ADD CONSTRAINT book_disclosure_officer_name_sealed_length CHECK (octet_length(officer_name_sealed) BETWEEN 34 AND 2033);
