# ADR-017 — Every hop is TLS, every disk and backup is encrypted, and in a professional deployment each entrance's personal data is sealed under the entrance's own key — asserted at start, failing closed

| | |
|---|---|
| **Status** | **Accepted** · 2026-12-27 — the owner: “Continue as recommended” (project chat, 16:15 Sofia, answering “Encryption design: accept or change it”). Q1–Q6 in §7 take their recommended answers |
| **Date** | 2026-12-27 |
| **Deciders** | Stoyan Dimitrov (owner). Counsel is not a co-decider: GDPR art. 32 asks for appropriate technical measures, which is this ADR; *what* may be erased stays with PM-SEC-007's own slice |
| **Supersedes** | — (adds to ADR-002's RLS backstop; replaces nothing) |
| **Blocks** | Any code for PM-SEC-010: the start-up compliance check, the keyring, the field cipher, a TLS-enabled CI database. A `PROFESSIONAL` go-live with real personal data |

---

## 1 Context

**The rules.**

- **PM-SEC-010** (MUST, GDPR art. 32, PMC): "All data MUST be encrypted in transit and at rest, with tenant-level key separation for professional deployments." Acceptance: "Encryption settings are asserted by an automated compliance check, not by documentation alone."
- **PM-SEC-005** (MUST, GDPR art. 6, 30, BOTH): "Processing MUST rest on a documented legal basis per purpose; the system MUST hold a records-of-processing register." Acceptance: "Purpose is attached to each data category."
- **PM-PMC-007** (MUST, GDPR art. 32, fiduciary duty, PMC): "The system MUST be multi-tenant at portfolio level with hard data isolation per building; staff access MUST be granted per building." Acceptance: "A property officer assigned to Building A cannot read Building B."
- **PM-SEC-007** (MUST, GDPR art. 12, 15–21, BOTH): "Data-subject rights (access, rectification, erasure where applicable, objection) MUST be serviceable within the statutory deadline." Cited for crypto-shredding (§2.5), not implemented here.

**How the rule's words map onto ours.** "Tenant" in PM-SEC-010 and "building" in PM-PMC-007 are the catalogue's words; the isolation unit is the **Entrance** (ADR-005). Tenant-level key separation therefore means **per-entrance** key separation — not per firm. The firm is the most transient party in the model (ADR-005 §1, чл. 19); a key that belonged to the firm would have to be re-encrypted at every handover.

**The decisions it must satisfy.** ADR-003: one Postgres, schema per module, three deployables. ADR-005: `entrance_id` is the only isolation key, the entrance owns its record. ADR-002: the policy module decides, RLS by `entrance_id` is an independent backstop (built for `money` and `identity_org` so far — amendments 2026-12-20) and is explicitly "a backstop against a logic error, not against injection". ADR-016 §2.9: personal data is minimised before it reaches a model; this ADR covers it at rest and on the wire.

**What exists today** (grep of `app/src/main/resources`, `infra/`, `.github/workflows`, `docs/DEVBRIEF.md`):

- `application.yml`: `DB_URL` defaults to `jdbc:postgresql://localhost:5432/domuvai?currentSchema=…` — **no `sslmode`**, so the driver's default (`prefer`) accepts an unencrypted connection without saying so.
- The api validates tokens from `DOMUVAI_AUTH_ISSUER`; nothing checks that the issuer URL is `https`. `infra/keycloak/domuvai-realm.json` has `"sslRequired": "external"`.
- CI's Postgres and e2e stack run without TLS (`http://localhost:3000`).
- No hosting, volume, backup or KMS is chosen; DEVBRIEF says nothing on encryption.

So no encryption property is asserted anywhere. PM-SEC-010's acceptance rules out the cheap answer — "the cloud encrypts disks" written in a document.

**Operating reality.** One to two people, no signed pilot firm, no provider. Whatever is chosen must be cheap to run before the first firm and must not need a re-architecture after it.

---

## 2 Decision

### 2.1 In transit — TLS on every hop, verified, never "preferred"

| Hop | Required |
|---|---|
| Browser → `web` | HTTPS only; HTTP answers only with a redirect; HSTS; the BFF session cookie (ADR-011) is `Secure`, `httpOnly`, `SameSite` |
| `web` BFF → `api` | HTTPS with a verified server certificate, also inside a private network |
| `api`, `worker` → Postgres | `sslmode=verify-full` with the server CA named (`sslrootcert`); the server refuses non-TLS connections (`hostssl` only) |
| `api`, `web` → IdP (ADR-011) | `https` issuer and JWKS; certificate verified by the platform trust store |
| `api`, `worker` → outbound providers (signing, ADR-015; model, ADR-016) | `https` only, verified |

TLS 1.2 is the floor and 1.3 preferred; no certificate check is disabled anywhere, in any profile that serves a real person.

### 2.2 At rest — the volume, the backups, the files

- **Layer 1, everything:** the database volume, its WAL archive, every backup and every stored file (documents, evidence) are encrypted by the platform's storage encryption.
- **Backups carry a key separate from the live volume's**, customer-managed in the KMS, so a backup copy taken elsewhere is not readable with the volume's key alone.
- Layer 1 protects against a lost disk or a stolen snapshot. It does **not** separate one entrance from another — every entrance shares the volume key. §2.3 is the separation.

### 2.3 Per-entrance key separation — envelope encryption of personal-data fields

**Chosen: option A (§3).**

- **Each entrance has its own key-encryption key (KEK) in the KMS.** The KEK never leaves the KMS. A per-entrance data-encryption key (DEK) is generated, used in the application, and stored only **wrapped** by the entrance's KEK.
- **What is encrypted: the personal-data fields**, as the records-of-processing register (PM-SEC-005) classifies them — e.g. names, ЕГН, contact details, IBANs, declarations' personal content, uploaded personal documents. The register is the one home of that classification; a field marked personal there is stored through the cipher, and a gate keeps the two equal (§2.4). Ledger amounts, ideal parts, dates, decisions' tallies and every `entrance_id` stay plaintext: constraints, double-entry checks and RLS need them (ADR-006).
- **Equality look-ups on an encrypted field** (find a party by ЕГН) use a **blind index** — a keyed hash under a per-entrance key — never the plaintext.
- **One cipher, one place.** A single field-cipher port in the platform layer (`zues.app`, beside `ScopedDataSource`), not a fifteenth module (ADR-003 keeps fourteen). A module encrypts and decrypts only through it; no module holds or reads a key. The port takes the `entrance_id` the RLS scope already carries (ADR-002 amendment, RLS-01), so the key used is always the scope's.
- **RLS stays.** Key separation adds to the policy module and RLS; it replaces neither. A read that crosses an entrance by a logic error now meets three walls: the policy, the row policy, and a ciphertext it cannot open.
- **In both modes.** Required by PM-SEC-010 for `PROFESSIONAL`; built once, and applied in `SELF_MANAGED` too (one code path, §7 Q1).
- **Handover changes nothing.** The key is the entrance's (ADR-005): a new firm's mandate changes who may read, not which key seals the data. The offboarding export (PM-PMC-010) decrypts under the entrance's key and leaves it in place.

### 2.4 Asserted by an automated check — at start and in CI, failing closed

**At start (`api` and `worker`).** The application refuses to start — as it already does for an issuer with no audience — unless:

1. The JDBC URL carries `sslmode=verify-full` and a named root certificate, **and** the live connection reports TLS (`select ssl from pg_stat_ssl where pid = pg_backend_pid()` is true).
2. The IdP issuer, `DOMUVAI_WEB_URL` / the api's public URL and every configured outbound provider URL are `https`.
3. The KMS answers, and a canary value round-trips (wrap → unwrap) under a KEK.
4. Every entrance that holds a personal-data row has a KEK in the KMS and a wrapped DEK in the keyring; an entrance without one is a start failure, not a lazy creation on first write.
5. The storage layer reports encryption on for the volume and the backup set (read from the provider's API, not from configuration). Until a provider exists this line reports `UNVERIFIED`, and `UNVERIFIED` fails closed in `PROFESSIONAL`.

The result — each assertion, pass or fail, the KMS key ids, never a key — is logged at start and kept as evidence.

**The only escape** is a local-development switch, named, logged at start on every boot, and refused when a real issuer is configured (§7 Q4). There is no "warn and continue".

**In CI.**

- The IT Postgres runs **with TLS** and the ITs connect with `verify-full`, so assertion 1 is exercised, not skipped.
- An IT that starts the context with `sslmode=prefer`, with an `http` issuer, with a missing entrance key, and with a failing canary, and expects each to stop the start — the check broken on purpose (standing rule).
- A gate that fails when a field the register marks personal is mapped without the cipher, or the cipher is used on a field the register does not list.
- A gate over the deployment manifests (once `infra/` holds them): no `sslmode` other than `verify-full`, no `http://` service URL, the cookie `Secure` in production.

### 2.5 Crypto-shredding — how a key serves erasure (PM-SEC-007)

- **An entrance that has left** and whose retention has run out: destroying its KEK in the KMS makes every copy of its personal data unreadable — the live database, the WAL archive and every backup — without rewriting a backup. The destruction is an audited act (PM-SEC-004).
- **One person's erasure, where applicable**: each party has a DEK of their own, wrapped under the entrance's KEK, held in a key table that is excluded from the long-retention backup set. Destroying that wrapped DEK shreds the person's fields everywhere once the key table's own short backups age out (§7 Q3).
- **What is erasable, and when**, is not decided here. The book, protocols and accounting records have statutory retention; PM-SEC-007 says "where applicable". That is PM-SEC-007's slice, with counsel where the law is unclear. No retention period is written in this ADR.

### 2.6 What does not change

ADR-002, ADR-003, ADR-005 stay as written: one Postgres, schema per module, `entrance_id` as the only isolation key, no `Policy.MATRIX` line added. No legal number is introduced. No provider or KMS vendor is chosen (§6).

---

## 3 Options considered

### 3.1 Key separation

| Option | Complexity | Separates entrances cryptographically | Against ADR-003 / ADR-005 | Verdict |
|---|---|---|---|---|
| **A · Per-entrance DEKs, KEK per entrance in a KMS (envelope), personal-data fields only** ✅ | Medium: one cipher port, a keyring table, a KMS client, blind indexes | **Yes** — a wrong-scope read yields ciphertext | Keeps one Postgres; the key is the entrance's, so it survives every handover | **Chosen** |
| B · Per-firm database or cluster | High: one cluster per firm, migrations × N | Only between firms — two entrances of one firm share everything | Breaks ADR-003 (one Postgres) and inverts ADR-005: the firm becomes the partition, and every handover becomes a data migration between clusters — exactly what чл. 19 makes routine | Rejected |
| B′ · Per-entrance database | Very high: thousands of databases for one to two people | Yes | Breaks ADR-003; cross-entrance features (a firm's portfolio view) become fan-out queries | Rejected |
| C · Per-entrance schema with RLS only | Medium | **No** — one key encrypts every schema; RLS is access control, not a key | Contradicts schema-per-module (ADR-003) | **Rejected for key separation**; RLS stays as ADR-002's backstop |
| D · Disk / TDE encryption only | Low | No — one key for all entrances | Fits | Rejected as the answer to "tenant-level"; kept as layer 1 (§2.2) |

**The distinction between A and its nearest rival, B, is the whole decision.** B separates on the firm — the party the law makes transient — and leaves entrances of one firm unseparated, which is precisely PM-PMC-007's case (officer of Building A, Building B). A separates on the entrance, the unit the law constitutes, at the cost of encrypting fields in the application.

### 3.2 Where the KEK sits

| Option | Verdict |
|---|---|
| **One KMS key per entrance** ✅ | Recommended: destroying an entrance's data is one KMS operation, separately audited and access-controlled per key |
| One KMS master key, per-entrance DEKs wrapped under it | Cheaper per key; separation becomes purely cryptographic in our code, and shredding an entrance means deleting a database row that backups still hold. The fallback if per-key cost bites (§5) |

---

## 4 Consequences

**Good**

- PM-SEC-010 is met by a property a machine checks on every start, not a sentence in a document.
- A logic error that crosses entrances (the failure RLS exists for) yields ciphertext, and an injection that escapes the RLS role (ADR-002's stated gap) still cannot read another entrance's personal fields without that entrance's key.
- Erasure from backups becomes possible without rewriting them.
- Handover, offboarding and the one-Postgres topology are untouched.

**Bad, and accepted**

- **Encrypted fields leave SQL.** No `LIKE`, sort, range or constraint on a sealed field; equality only through a blind index. Screens that search names must search a decrypted page in the application or a blind index; a bulk report decrypts row by row.
- **The KMS is on the critical path.** At start (the check) and on a DEK cache miss. The DEK cache lives in memory only, per process, with a bounded lifetime (an operational setting, not a legal number).
- **Key count grows with entrances.** One KMS key per entrance has a running cost per key; §5 names when to switch.
- **CI gets heavier:** a TLS Postgres with generated certificates for every IT run.
- **Existing rows** in a deployment must be encrypted by a one-off, audited migration job before `PROFESSIONAL` goes live; until then the check fails closed.
- **Local development** needs either a TLS Postgres or the named escape (§7 Q4).

**How it is enforced** — §2.4: the start-up check (fail closed), its ITs that break each assertion on purpose, the register-vs-cipher gate, and the manifest gate. A property none of these reads is not claimed as met.

---

## 5 What would reverse this

- **A chosen managed Postgres cannot do `verify-full`** with a published CA → choose another provider; the requirement does not soften.
- **The per-key KMS cost exceeds the hosting cost of the entrances it serves**, measured at the first invoice that shows it → move to §3.2's master-KEK option; the cipher port's interface does not change.
- **A screen the law requires** (e.g. a register search) **cannot be served by blind indexes and page-level decryption within its response budget** → that field moves to layer-1 protection only, by an amendment naming the field and the rule.
- **Counsel or the supervisory authority states field-level encryption is not required** → the field cipher may stay but the start-up assertion 4 could relax; that is an amendment, not a code change.

---

## 6 Deferred

- **Hosting, managed Postgres and KMS vendor** — the provider slice, against these criteria: EU-resident processing and key storage; a KMS with per-key access policy, per-key audit log and scheduled destruction; customer-managed keys for backups; managed Postgres with `hostssl`-only and `verify-full`; an API that reports volume and backup encryption, so assertion 5 can read it.
- **Which fields are personal data** — the records-of-processing register's slice (PM-SEC-005); this ADR only binds the cipher to it.
- **Erasure scope and retention** — PM-SEC-007's slice, with counsel.
- **Key rotation cadence** and the DEK cache lifetime — operational configuration set in the first keyring slice.
- **The order of slices** — likely: (1) start-up check for transit (assertions 1–2) and a TLS CI database; (2) keyring + KMS port + assertion 3–4; (3) field cipher on the first personal-data fields; (4) assertion 5 once a provider exists.

---

## 7 Open questions for the owner — each with a recommended answer

**Answered 2026-12-27:** the owner accepted every recommended answer below (“Continue as recommended”).

| # | Question | Recommended answer |
|---|---|---|
| Q1 | Apply per-entrance keys in `SELF_MANAGED` too, though PM-SEC-010 asks only for professional deployments? | **Yes.** One code path; the cost of one more key is small; a self-managed entrance that later hires a firm needs no re-encryption |
| Q2 | One KMS key per entrance, or one master key wrapping per-entrance DEKs? | **One KMS key per entrance** (§3.2); switch to the master-key option only on §5's measured cost trigger |
| Q3 | Per-person DEKs for erasure, in a key table outside the long-retention backups? | **Yes**, so an individual's erasure, where the law allows it, reaches backups; what is erasable stays with PM-SEC-007's slice |
| Q4 | May a developer run without TLS locally? | **Only through a named switch**, logged on every start, refused whenever a real issuer is configured; CI never uses it |
| Q5 | Is `UNVERIFIED` storage encryption (no provider yet) a start failure? | **In `PROFESSIONAL`, yes** (fail closed); in `SELF_MANAGED` and development, a logged warning until a provider exists |
| Q6 | Accept this ADR as Proposed → Accepted, unblocking the first slice (transit check + TLS CI database)? | **Accept**; the first slice touches no stored data and is reversible |
