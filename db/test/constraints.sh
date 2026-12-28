#!/usr/bin/env bash
# Every invariant the schema claims to enforce, tried against a deliberate
# violation. A constraint never run against a failure is not a constraint.
# Run against a fresh database with every app/src/main/resources/db/migration/V*.sql applied in version order, as
# Flyway does: each file in one transaction (psql -1), with the app's search_path (application.yml, currentSchema).
set -uo pipefail
PSQL="psql -h ${PGHOST:-/tmp} -p ${PGPORT:-55432} -U postgres -d ${PGDATABASE:-domuvai} -v ON_ERROR_STOP=1 -q"
pass=0; fail=0

# expect_reject_by <name> <reason> <sql>   — the SQL must fail, and for that reason: a constraint's name, or the text
# its trigger raises. A fixture missing some other column is refused first and would pass for the wrong reason (#148)
expect_reject_by() {
  local name="$1" constraint="$2" out; shift 2
  if out=$(echo "$1" | $PSQL 2>&1 >/dev/null); then
    printf '  \033[31m✗ %s — ACCEPTED, should have been rejected\033[0m\n' "$name"; fail=$((fail+1))
  elif grep -qF -- "$constraint" <<<"$out"; then
    printf '  ✓ %s (%s)\n' "$name" "$constraint"; pass=$((pass+1))
  else
    printf '  \033[31m✗ %s — rejected, but not by %s: %s\033[0m\n' "$name" "$constraint" "$(head -1 <<<"$out")"; fail=$((fail+1))
  fi
}
# expect_accept <name> <sql>   — the SQL must succeed (guards against over-tight rules)
expect_accept() {
  local name="$1"; shift
  if echo "$1" | $PSQL >/dev/null 2>&1; then
    printf '  ✓ %s\n' "$name"; pass=$((pass+1))
  else
    printf '  \033[31m✗ %s — REJECTED, should have been accepted\033[0m\n' "$name"; fail=$((fail+1))
  fi
}

SEED="
INSERT INTO registry.condominium(id,address) VALUES ('11111111-0000-4000-8000-000000000001','ул. Тест 1');
INSERT INTO registry.entrance(id,condominium_id,label,management_form)
  VALUES ('22222222-0000-4000-8000-000000000001','11111111-0000-4000-8000-000000000001','А','GA');
INSERT INTO registry.party(id,full_name,entrance_id)
  VALUES ('33333333-0000-4000-8000-000000000001','Иван Иванов','22222222-0000-4000-8000-000000000001');
"
echo "$SEED" | $PSQL >/dev/null 2>&1

echo "PM-ORG-002 — ideal parts sum to exactly 100%"
expect_reject_by "99.9999% is rejected" "must be 100.0000 or empty (PM-ORG-002)" "BEGIN;
  INSERT INTO registry.unit(id,entrance_id,designation,unit_type,ideal_parts_pct)
  VALUES (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','x1','FLAT',99.9999);
COMMIT;"
expect_accept "100.0000% across two units is accepted" "BEGIN;
  INSERT INTO registry.unit(id,entrance_id,designation,unit_type,ideal_parts_pct) VALUES
    ('44444444-0000-4000-8000-000000000001','22222222-0000-4000-8000-000000000001','a1','FLAT',60.0000),
    ('44444444-0000-4000-8000-000000000002','22222222-0000-4000-8000-000000000001','a2','FLAT',40.0000);
COMMIT;"

echo "PM-FEE-016 — money is integer minor units"
expect_reject_by "a fractional amount is rejected" money_minor_check "
  INSERT INTO money.charge_run(id,entrance_id,period,legal_date,basis,basis_hash,law_version,engine_version,status)
   VALUES ('55555555-0000-4000-8000-000000000001','22222222-0000-4000-8000-000000000001','2026-09','2026-09-13','{}','h','1.3','0.1.0','COMPLETE');
  INSERT INTO money.charge_line(id,entrance_id,charge_run_id,unit_id,component,allocation_key,quantity,amount_minor,derivation,decision_id)
   VALUES (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','55555555-0000-4000-8000-000000000001','44444444-0000-4000-8000-000000000001','MANAGEMENT','PER_PERSON',1,42.5,'x','d1');"

echo "PM-FEE-015 — an issued charge line is never rewritten"
expect_accept "the update is silently ignored, not applied" "
  INSERT INTO money.charge_line(id,entrance_id,charge_run_id,unit_id,component,allocation_key,quantity,amount_minor,derivation,decision_id)
   VALUES ('66666666-0000-4000-8000-000000000001','22222222-0000-4000-8000-000000000001','55555555-0000-4000-8000-000000000001','44444444-0000-4000-8000-000000000001','MANAGEMENT','PER_PERSON',1,1000,'x','d1');
  UPDATE money.charge_line SET amount_minor = 9999 WHERE id='66666666-0000-4000-8000-000000000001';
  SELECT 1/(CASE WHEN (SELECT amount_minor FROM money.charge_line
    WHERE id='66666666-0000-4000-8000-000000000001') = 1000 THEN 1 ELSE 0 END);"

echo "ADR-006 — a journal must balance to zero"
expect_reject_by "a one-sided journal is rejected" "does not balance" "BEGIN;
  INSERT INTO money.posting(id,entrance_id,journal_id,account,amount_minor,value_date,unit_id,acting_user_issuer,acting_user_id)
   VALUES (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','77777777-0000-4000-8000-000000000001','RECEIVABLE',5000,'2026-09-13',
     '44444444-0000-4000-8000-000000000001','https://id.example','manager-1');
COMMIT;"
expect_accept "both legs together are accepted" "BEGIN;
  INSERT INTO money.posting(id,entrance_id,journal_id,account,amount_minor,value_date,unit_id,acting_user_issuer,acting_user_id) VALUES
   (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','88888888-0000-4000-8000-000000000001','RECEIVABLE',5000,'2026-09-13',
     '44444444-0000-4000-8000-000000000001','https://id.example','manager-1'),
   (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','88888888-0000-4000-8000-000000000001','INCOME',-5000,'2026-09-13',NULL,'https://id.example','manager-1');
COMMIT;"

echo "PM-PMC-013 — every posting names the individual who made it"
for actor in "NULL,NULL" "'https://id.example',NULL" "'https://id.example','  '"; do
  expect_reject_by "a posting naming nobody ($actor) is rejected" posting_names_its_actor "BEGIN;
  INSERT INTO money.posting(id,entrance_id,journal_id,account,amount_minor,value_date,unit_id,acting_user_issuer,acting_user_id) VALUES
   (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','99999999-0000-4000-8000-000000000001','RECEIVABLE',5000,'2026-09-13',
     '44444444-0000-4000-8000-000000000001',$actor),
   (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','99999999-0000-4000-8000-000000000001','INCOME',-5000,'2026-09-13',NULL,$actor);
COMMIT;"
done

echo "PM-GOV-004 — a mandate ends after it starts (its term is the law module's, read where it is recorded: V202610110812)"
expect_reject_by "a mandate ending on its first day is rejected" management_mandate_check "
  INSERT INTO identity_org.management_mandate(id,entrance_id,body,valid_from,valid_to)
   VALUES (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','BM','2026-01-01','2026-01-01');"
expect_accept "a two-year mandate is accepted" "
  INSERT INTO identity_org.management_mandate(id,entrance_id,body,valid_from,valid_to)
   VALUES (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','BM','2026-01-01','2028-01-01');"

echo "PM-ORG-005 — no double counting of a co-owner's vote"
expect_reject_by "overlapping title periods for one party and unit are rejected" \
  title_unit_id_party_id_title_role_daterange_excl "
  INSERT INTO registry.title(id,entrance_id,unit_id,party_id,title_role,share,valid_from,valid_to) VALUES
   (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','44444444-0000-4000-8000-000000000001','33333333-0000-4000-8000-000000000001','OWN',0.5,'2026-01-01','2027-01-01'),
   (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','44444444-0000-4000-8000-000000000001','33333333-0000-4000-8000-000000000001','OWN',0.5,'2026-06-01',NULL);"

echo "PM-VOTE-012 — a decision carries its denominator"
# A convened assembly (convener, office, place, login), a typed agenda item, and a decision on it: every column the
# schema requires is stated, so the only thing wrong in the rejected case is the denominator. Rolled back either way.
decision_with() { echo "BEGIN;
  INSERT INTO assembly.assembly(id,entrance_id,scheduled_at,mode,status,convened_by,convened_as,place,
     convened_login_issuer,convened_login_subject)
   VALUES ('99999999-0000-4000-8000-000000000001','22222222-0000-4000-8000-000000000001',now(),'IN_PERSON','DRAFT',
     '33333333-0000-4000-8000-000000000001','BM','входа','https://idp.test','s1');
  INSERT INTO assembly.agenda_item(id,entrance_id,assembly_id,ordinal,text,majority_rule_id,item_type)
   VALUES ('99999999-0000-4000-8000-000000000002','22222222-0000-4000-8000-000000000001',
     '99999999-0000-4000-8000-000000000001',1,'t','MAJ-50','GENERAL');
  INSERT INTO assembly.decision(id,entrance_id,assembly_id,agenda_item_id,session_no,majority_rule_id,denominator,
     comparison,threshold_pct,represented,tally_for,tally_against,tally_abstain,outcome,status,basis,basis_hash,
     closed_by,login_issuer,login_subject,law_version,engine_version)
   VALUES (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','99999999-0000-4000-8000-000000000001',
     '99999999-0000-4000-8000-000000000002',1,'MAJ-50','$1','MORE_THAN',50,100,60,40,0,'PASSED','FINAL','{}',
     repeat('0',64),'33333333-0000-4000-8000-000000000001','https://idp.test','s1','1.3','0.1.0');
ROLLBACK;"; }
expect_accept "a stated denominator (TOTAL) is accepted" "$(decision_with TOTAL)"
expect_reject_by "an invented denominator is rejected" decision_denominator_check "$(decision_with WHATEVER)"

echo "PM-FUND-005 / PM-PMC-008 — one IBAN, one entrance, one purpose"
expect_reject_by "a second entrance reusing the same IBAN is rejected" fund_account_iban_key "
  INSERT INTO registry.entrance(id,condominium_id,label,management_form)
   VALUES ('22222222-0000-4000-8000-000000000002','11111111-0000-4000-8000-000000000001','Б','GA');
  INSERT INTO money.fund_account(id,entrance_id,iban,purpose,holder_party,holder_name,holder_kind) VALUES
   (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','BG00TEST1','REPAIR_RENEWAL','33333333-0000-4000-8000-000000000001','Иван Иванов','MANAGER'),
   (gen_random_uuid(),'22222222-0000-4000-8000-000000000002','BG00TEST1','REPAIR_RENEWAL','33333333-0000-4000-8000-000000000001','Иван Иванов','MANAGER');"

echo "PM-REG-008 — a filing is not done until acknowledged"
expect_reject_by "an ack reference without an ack timestamp is rejected" registry_filing_check "
  INSERT INTO compliance.registry_filing(id,entrance_id,registry,filed_at,ack_ref)
   VALUES (gen_random_uuid(),'22222222-0000-4000-8000-000000000001','MUNICIPAL',now(),'REF-1');"

echo "PM-DOC-001 — documents are immutable"
expect_accept "a delete is silently ignored, not applied" "
  INSERT INTO evidence.sealed_blob(entrance_id,content_hash,bytes_sealed,stored_hash)
   VALUES ('22222222-0000-4000-8000-000000000001',encode(sha256('n'::bytea),'hex'),'s'::bytea,encode(sha256('s'::bytea),'hex'));
  INSERT INTO evidence.document(id,entrance_id,entity_ref,kind,content_hash,author_party_id,media_type,document_key,version_no)
   VALUES ('aaaaaaaa-0000-4000-8000-000000000001','22222222-0000-4000-8000-000000000001',
     'assembly:99999999-0000-4000-8000-000000000001','NOTICE',encode(sha256('n'::bytea),'hex'),
     '33333333-0000-4000-8000-000000000001','text/plain','aaaaaaaa-0000-4000-8000-000000000001',1);
  DELETE FROM evidence.document WHERE id='aaaaaaaa-0000-4000-8000-000000000001';
  SELECT 1/(CASE WHEN EXISTS (SELECT 1 FROM evidence.document
    WHERE id='aaaaaaaa-0000-4000-8000-000000000001') THEN 1 ELSE 0 END);"

printf '\n%d passed, %d failed\n' "$pass" "$fail"
[ "$fail" -eq 0 ] || exit 1
