# Local Wellness Record Foundation Requirements

## Metadata
- Requirement set: Local wellness record foundation
- Identifier prefix: `PH-FOUND`
- Version/status: 0.1 / Draft for review
- Owner/approvers: Product owner; privacy, security, accessibility, data, and
  engineering owners to be named
- Jurisdictions: Global rollout target; release remains gated by region-specific
  review
- Target release: MVP foundation
- Related scope: [`../product-discovery.md`](../product-discovery.md)
- Dependencies: Android minimum/target SDK decision and persistence architecture
  ADR
- Dependants: Nutrition, hydration, activity, sleep, body measurements, Health
  Connect, trends, personalization, and reminders

## Problem and user value
The app needs one trustworthy local record model before individual wellness
features are built. Without it, each feature could handle source, time, correction,
deletion, encryption, export, and failure differently. The foundation lets an adult
use core tracking offline, understand where records came from, correct mistakes,
and retain control of copies without creating an account.

## Scope

### Included
- A common envelope for all MVP wellness records.
- Encrypted local persistence and Keystore-backed key protection.
- Create, read, update, correction, entered-in-error, and deletion semantics.
- Source and transformation provenance.
- Atomic offline writes, migrations, integrity checks, and recovery behavior.
- Category-selective passphrase-encrypted backup/export to a user-selected
  document provider, such as the user's own Google Drive.
- Restore from a supported backup with preview and conflict handling.
- Complete local deletion.

### Excluded
- Cloud accounts, server synchronization, scheduled cloud backup, and vendor
  storage APIs.
- Sharing records with another person or organization.
- Clinical interpretation, records, terminology normalization, or alerts.
- Domain-specific fields for nutrition, hydration, activity, sleep, and
  measurements; those use the common envelope but have separate requirements.
- Android Health Connect permission and import behavior beyond reserving external
  provenance identifiers.

### Assumptions
- One adult uses one local profile per app installation.
- The app has no server dependency for any requirement in this set.
- Android's Storage Access Framework can expose device or user-configured cloud
  document providers, such as Google Drive, without granting broad storage
  permission.
- Automatic Android backup cannot satisfy the required granular, explicit consent
  and is excluded for wellness records and cryptographic material.

### Open decisions
- Minimum supported Android API level and supported device security baseline.
- Room-compatible encryption implementation and cryptographic library.
- Versioned encrypted-container format and MIME type.
- Passphrase KDF parameters after representative-device performance testing.
- Whether app preferences, excluding health values and free text, are eligible for
  Android automatic backup.
- Maximum backup size and free-space thresholds.

These decisions require an architecture ADR and security approval before
implementation starts.

## Classification
- Feature class: Personal wellness record infrastructure.
- Clinical-safety level: Low; stores and moves data but must not interpret it.
- Privacy sensitivity: Health and wellness data, including potentially sensitive
  free text.
- Security impact: High; compromise could expose the complete local record.
- Accessibility impact: High; correction, deletion, backup, and recovery must be
  independently operable.
- Interoperability impact: Internal schema and user-controlled portable backup,
  not a clinical interoperability format.

## Personas and journeys
- A user records wellness data without connectivity and sees it after restarting
  the app.
- A user identifies an incorrect entry, sees its origin, and corrects it without
  erasing the history of what changed.
- A user selects nutrition and sleep, creates an encrypted backup, and saves it to
  a document provider of their choice.
- A user previews a backup on a replacement device and restores selected categories
  without silently overwriting existing records.
- A screen-reader user completes export, restore, and deletion with equivalent
  status and error information.

## Functional requirements

### PH-FOUND-001: Common record identity
The app shall assign every wellness record an immutable, locally unique identifier
and store its record type and schema version.

- **Rationale:** Enables stable references, idempotency, migration, and export.
- **Preconditions/trigger:** A manual, imported, restored, or calculated record is
  accepted for persistence.
- **Inputs/validation:** Identifier must be generated locally using a
  collision-resistant scheme; record type must be from the released allow list;
  schema version must be supported.
- **Main flow:** Validate, assign identity, and persist in the same transaction as
  the domain payload.
- **Failure flow:** Reject unsupported types or versions with an actionable error;
  do not create a partial envelope.
- **Authorization/consent:** Current local app user only.
- **Output/audit:** Record identifier and a metadata-only local audit event.
- **Acceptance:** Repeated creation produces distinct identifiers; process restart
  does not alter them; envelope and payload cannot exist independently.
- **Evidence:** Unit, property, transaction-failure, and schema tests.

### PH-FOUND-002: Record time semantics
The app shall preserve event time, timezone offset, time precision, and the local
created and last-modified instants for every record.

- **Rationale:** Wellness trends become misleading when travel, daylight saving,
  uncertain dates, or imports are normalized silently.
- **Inputs/validation:** Event time may be an instant, local date/time with offset,
  or date-only value according to the domain schema; precision is explicit.
- **Main flow:** Store original time representation and normalized instant only
  when conversion is unambiguous.
- **Alternative flow:** Preserve date-only or otherwise uncertain time without
  inventing a time or offset.
- **Failure flow:** Reject impossible dates and ambiguous values that the user has
  not resolved.
- **Output/audit:** Time metadata and any explicit conversion are included in
  provenance.
- **Acceptance:** DST overlap/gap, timezone travel, date-only, and changed-device
  timezone test vectors round-trip without silent shifts.
- **Evidence:** Property and localization tests.

### PH-FOUND-003: Provenance
The app shall identify each record's original source as manual, Health Connect, or
calculated; preserve its ordered acquisition history, including backup restores;
and preserve the available source details without presenting source as clinical
validity.

- **Inputs/validation:** Original source type; source application/device when
  supplied; external record identifier and version when supplied; ordered
  acquisition events with method and time; original unit/value representation;
  transformation identifiers.
- **Main flow:** Display a plain-language source summary from every record detail
  view.
- **Failure flow:** Mark unavailable fields as unknown; never fabricate source
  details.
- **Output/audit:** Provenance changes are versioned with the record.
- **Acceptance:** Every stored record has an original source type and at least one
  acquisition event; restore appends a restore acquisition event without changing
  the original source or supplied identifiers; UI and export expose the same
  provenance, and backup/restore preserves the complete chain.
- **Evidence:** DAO, UI, and export contract tests.

### PH-FOUND-004: Validation without interpretation
The app shall validate structure, type, required fields, unit support, and
technically representable ranges before persistence without labeling a health
value normal, abnormal, safe, or dangerous.

- **Alternative flow:** Domain requirements may flag an implausible value for user
  confirmation when an approved technical plausibility range exists.
- **Failure flow:** Keep the user's in-progress input, identify the affected field,
  explain the technical constraint, and do not persist a partial record.
- **Acceptance:** Boundary, malformed, NaN/infinite, unsupported-unit, and
  locale-formatted inputs follow the released domain validation table.
- **Evidence:** Parameterized and property-based tests.

### PH-FOUND-005: Atomic offline persistence
The app shall complete all core create, view, update, correction, and deletion
operations without network access and commit each logical change atomically.

- **Failure flow:** On process death, storage exhaustion, or write failure, the
  prior consistent state remains readable and the user receives a recoverable
  error.
- **Output/audit:** UI changes only after durable commit succeeds.
- **Acceptance:** Fault injection at each transaction boundary creates no orphaned,
  half-updated, or falsely confirmed record.
- **Evidence:** Instrumented offline, process-death, and storage-failure tests.

### PH-FOUND-006: Encrypted local persistence
The app shall encrypt persisted wellness payloads, provenance, audit data, and
sensitive preferences at rest using an approved authenticated-encryption design
whose root key is non-exportable and protected by Android Keystore when the device
supports it.

- **Main flow:** Generate keys using a cryptographically secure random source on
  first use and restrict them to required cryptographic purposes.
- **Alternative flow:** Hardware-backed protection is preferred when available;
  absence of StrongBox alone must not make the app unusable.
- **Failure flow:** A missing, invalidated, or inaccessible key must produce an
  explicit recovery state; the app must never create a replacement key and present
  old ciphertext as an empty successful record.
- **Output/audit:** Diagnostic state may contain error class and security level but
  no key material, health value, identifier, or free text.
- **Acceptance:** Supported database, journal, temporary, and index artifacts do
  not expose known seeded health values under forensic string inspection; tampered
  ciphertext is rejected; keys are absent from backup and export.
- **Evidence:** Security review, device tests, artifact inspection, tamper tests,
  and key-invalidation tests.

### PH-FOUND-007: Correction and history
The app shall let users correct an editable record while preserving when the
correction occurred and which fields changed.

- **Main flow:** Show the current value by default and an accessible correction
  history on request.
- **Alternative flow:** Imported records that are not locally editable may be
  excluded or annotated according to their domain/integration requirements.
- **Failure flow:** A failed correction leaves the prior version current.
- **Output/audit:** Store previous and new field values in encrypted local history;
  do not place values in operational logs.
- **Acceptance:** Multiple corrections remain ordered, current-state queries return
  only the latest accepted version, and export preserves history.
- **Evidence:** Repository, UI, concurrency, and export tests.

### PH-FOUND-008: Entered-in-error and deletion
The app shall distinguish reversible `entered-in-error` status from permanent
local deletion.

- **Main flow:** Entered-in-error records are excluded from default trends but can
  be reviewed and restored by the user.
- **Deletion flow:** Permanent deletion requires clear confirmation identifying
  scope and irreversibility, then removes the record payload, provenance, and
  correction history in one transaction.
- **Failure flow:** Failed deletion must not report success.
- **Output/audit:** A deletion event may retain only non-identifying aggregate
  operation metadata if required for local integrity; no deleted value or free text
  remains.
- **Acceptance:** Deleted identifiers and seeded values are absent from normal
  queries, export, search indexes, and app-managed temporary files after cleanup.
- **Evidence:** DAO, UI, export, and artifact-inspection tests.

### PH-FOUND-009: Metadata-only local audit
The app shall maintain an encrypted, append-only local audit trail for create,
correct, status-change, delete, export, restore, migration, and integrity events.

- **Inputs:** Event type, event time, result, app/schema version, and record
  identifier when the record still exists.
- **Data minimization:** No health values, user free text, passphrases, encryption
  keys, or exported file locations.
- **Retention:** Audit entries follow the local profile lifecycle and are included
  in complete deletion.
- **Acceptance:** Covered successful and failed operations create exactly the
  specified event; audit writes cannot turn a failed data operation into success.
- **Evidence:** Integration and privacy allow-list tests.

### PH-FOUND-010: Category-selective encrypted backup
The app shall let the user explicitly choose one or more released data categories
and create a passphrase-encrypted, versioned backup containing only those
categories and their required provenance and correction history.

- **Preconditions/trigger:** User initiates backup from settings.
- **Inputs/validation:** Selected categories, passphrase and confirmation, and
  destination selected through Android's document picker, for example a folder in
  the user's own Google Drive.
- **Main flow:** Show category descriptions and record counts; require at least one
  category; validate the passphrase against the approved strength policy; create a
  fresh salt and encryption parameters; stream an authenticated encrypted
  container to the selected URI; close it; then reopen the URI, verify the expected
  container length, authenticate the complete persisted container, and validate
  its manifest and category counts before reporting success.
- **Privacy:** The app must not learn or retain cloud-provider credentials. The
  passphrase must not be persisted, logged, included in the file, or copied to the
  clipboard automatically.
- **Failure flow:** Cancelled picker, unavailable provider, insufficient space,
  interrupted write, encryption failure, or inability to reopen or fully verify
  persisted bytes is reported as failure and does not mark a backup complete. The
  app attempts to remove an incomplete document when provider behavior permits and
  otherwise warns the user.
- **Output/audit:** Completion shows selected categories, record count, timestamp,
  container version, and integrity-verification result, but not the passphrase.
- **Acceptance:** Unselected categories and global free-text search indexes are
  absent; identical inputs produce different ciphertext; a modified or truncated
  persisted container fails readback verification and is not reported as complete;
  supported cloud document providers work through the system picker without broad
  storage permission.
- **Evidence:** Contract, cryptographic test-vector, provider,
  persisted-truncation/readback, cancellation, low-space, and privacy tests.

### PH-FOUND-011: Portable JSON payload
The decrypted backup payload shall use documented, UTF-8, versioned JSON with a
manifest, category files, stable field names, explicit units and time semantics,
and no implementation-specific database artifacts.

- **Main flow:** Export values without display rounding and preserve unknown
  optional fields during a same-version restore where supported.
- **Manifest:** Container/schema versions, creation instant, app version, included
  categories, per-category record counts, and checksums authenticated by the
  container.
- **Failure flow:** Serialization failure aborts the backup; malformed unsupported
  values are never silently omitted.
- **Acceptance:** JSON Schema validates every generated payload; multilingual text,
  large values within bounds, date-only records, correction history, and provenance
  round-trip without loss.
- **Evidence:** Schema, golden-file, compatibility, and round-trip tests.

### PH-FOUND-012: Backup restore and preview
The app shall restore a supported encrypted backup only after the user selects the
document, enters its passphrase, passes integrity and schema validation, reviews a
category/count preview, and confirms the selected categories.

- **Main flow:** Decrypt into bounded temporary storage, validate before database
  mutation, preview categories and counts, calculate conflicts, stage writes in
  atomic batches, then publish all selected records as one all-or-nothing restore
  operation.
- **Conflict flow:** Identical record/version pairs are skipped; differing records
  with the same identity are presented as conflicts and never silently overwrite
  local records. The user can keep local, restore as a separate copy where valid,
  or cancel.
- **Failure flow:** Wrong passphrase, tampering, unsupported future version,
  malformed JSON, insufficient storage, cancellation, or interrupted restore
  leaves existing records unchanged and yields an actionable error.
- **Cleanup:** Decrypted temporary data is app-private, never backed up, and removed
  after success, failure, or process recovery.
- **Acceptance:** Restore cannot mutate data before confirmation; cancellation or
  process death at any staging or publication boundary preserves the prior
  database; supported backups round-trip all selected data and histories.
- **Evidence:** Compatibility, conflict, fault-injection, and process-death tests.

### PH-FOUND-013: Android automatic-backup exclusion
The app shall explicitly exclude wellness records, audit data, search indexes,
temporary files, and cryptographic material from Android automatic cloud backup
and device-to-device backup rules.

- **Rationale:** User-controlled category selection and passphrase encryption are
  the only approved backup path for wellness data.
- **Acceptance:** Backup-rule inspection and Android backup/restore tests show that
  a fresh installation receives none of the excluded data.
- **Evidence:** Manifest/rule static test and platform backup/restore test.

### PH-FOUND-014: Complete local-data deletion
The app shall provide one accessible action to delete the complete local profile,
including wellness records, histories, audit data, derived indexes, suggestions,
temporary files, and local keys.

- **Preconditions:** The user has reviewed an explicit scope and irreversibility
  warning. The UI may remind the user to make an optional backup but must not force
  one.
- **Main flow:** Stop record access, delete data and app-managed temporary
  artifacts, delete associated keys, and return to first-run state.
- **Failure flow:** Report incomplete deletion and retry safely; do not return to a
  success-shaped empty state while known artifacts remain.
- **Boundary:** Copies the user previously saved through a document provider are
  outside app control; the confirmation must state this clearly.
- **Acceptance:** Relaunch shows first-run state; known seeded values are absent
  from app-controlled storage; old ciphertext cannot be decrypted with newly
  generated keys.
- **Evidence:** End-to-end deletion and forensic artifact tests.

### PH-FOUND-015: Schema migration and integrity recovery
The app shall version all persisted schemas, apply reviewed migrations
transactionally, and detect unsupported or corrupt storage before normal use.

- **Main flow:** Back up required internal state transactionally, migrate, verify
  invariants and record counts, then expose the new schema.
- **Failure flow:** Never use destructive migration for wellness data. Preserve the
  prior store when feasible and offer retry, encrypted backup when readable, or
  complete deletion. Do not silently discard records.
- **Acceptance:** Every supported upgrade path preserves released fields,
  provenance, corrections, and audit ordering; failed migrations never open a
  partially migrated store.
- **Evidence:** Migration matrix, golden databases, corruption, low-space, and
  rollback tests.

## Non-functional requirements

### PH-FOUND-NFR-001: Privacy minimization
The foundation shall collect no account identifier, advertising identifier,
location, contact, or cloud-provider credential. Operational logs, analytics, and
crash reports shall exclude record values, free text, passphrases, keys, document
URIs, and stable record identifiers.

### PH-FOUND-NFR-002: Accessibility
All foundation flows shall meet WCAG 2.2 AA-equivalent Android guidance. Controls
must have programmatic names, roles, states, and errors; focus order must be
logical; text must support platform scaling; status must not rely on color, sound,
or motion; and export/restore progress must be announced without focus loss.

### PH-FOUND-NFR-003: Performance budgets
Budgets shall be finalized after the minimum device profile is approved. Before
release, requirements must cover app-open database readiness, single-record write,
1,000-record query, migration, backup/restore throughput, memory, storage, and
battery. No unmeasured placeholder budget may pass release approval.

### PH-FOUND-NFR-004: Reliability
For tested supported devices, 100% of acknowledged writes shall survive process
restart, and all fault-injection scenarios shall leave either the complete old
state or complete new state. The product shall never acknowledge partial success.

### PH-FOUND-NFR-005: Cryptographic agility
Cipher, KDF, parameters, and container version shall be explicit metadata covered
by authentication. Implementations shall reject unknown algorithms and permit
future migration without weakening existing backups.

### PH-FOUND-NFR-006: Maintainability
Domain code shall depend on repository and cryptography interfaces rather than
Android UI, Room, Keystore, or document-provider implementations directly. Build
configuration shall lock dependency versions and security review shall cover every
cryptographic dependency.

### PH-FOUND-NFR-007: Localization
User-facing dates, numbers, and units shall follow locale preferences while stored
and exported values remain unambiguous. All strings, content descriptions, and
errors shall be localizable. Bidirectional text shall not corrupt identifiers,
values, or file metadata.

### PH-FOUND-NFR-008: Support diagnostics
The app may expose a user-invoked diagnostic summary containing app/schema version,
device API level, database health state, record counts by category, and
non-sensitive error codes. It shall require preview and explicit user action before
leaving the device.

## Data dictionary: common record envelope

| Field | Type | Required | Meaning and validation | Sensitivity/lifecycle |
|---|---|---:|---|---|
| `recordId` | string | Yes | Immutable collision-resistant local ID | Sensitive linkage; deleted with record |
| `recordType` | enum | Yes | Released domain type | Sensitive; exported when category selected |
| `schemaVersion` | integer | Yes | Positive supported payload version | Exported; retained through migration |
| `status` | enum | Yes | `active` or `entered-in-error` | Sensitive; editable with history |
| `eventTime` | structured time | Yes | Original time, offset, and precision | Sensitive health metadata |
| `createdAt` | instant | Yes | Durable first-commit time | Sensitive metadata; immutable |
| `modifiedAt` | instant | Yes | Latest accepted change time | Sensitive metadata |
| `originType` | enum | Yes | Manual, Health Connect, or calculated original source | Sensitive provenance |
| `sourceDetails` | object | Conditional | Allow-listed original app/device/external IDs and version | Sensitive; no source credential |
| `acquisitionHistory` | array | Yes | Ordered method/time events, including each backup restore | Sensitive provenance |
| `originalRepresentation` | object | Conditional | Original supplied value/unit when transformed | Health data; encrypted |
| `transformations` | array | No | Ordered transformation ID/version and time | Sensitive provenance |
| `payload` | typed object | Yes | Domain fields validated by record type/version | Health data; encrypted |
| `corrections` | array | No | Encrypted field-level prior/new values and times | Health data; deleted with record |

No field in this dictionary is eligible for advertising, sale, model training,
employer/insurer access, or unapproved telemetry.

## UX state model
Each operation shall expose only valid transitions:

`idle -> validating -> awaiting confirmation (when required) -> processing ->
success | recoverable error | terminal error`

- Cancellation returns to a stable prior state.
- Progress is determinate when total work is known and otherwise explains the
  current stage.
- Error messages identify what happened, whether existing data changed, and the
  safe next action.
- Destructive actions are visually and semantically distinct from ordinary
  navigation.
- No screen claims backup or deletion succeeded before durable finalization.

## Privacy and consent
- Local processing is the default and no account is required.
- Backup is purpose-specific, user-initiated, category-selective, and revocable by
  cancellation before completion.
- The destination provider, such as the user's own Google Drive, becomes an
  independent recipient chosen by the user; the app must explain that provider
  retention and deletion are outside app control.
- The app retains no destination permission beyond what is required for the
  user-requested operation unless a later requirement explicitly introduces
  scheduled backups.
- Complete deletion includes app-controlled data but cannot delete user-saved
  backup documents without the user selecting them.

## Safety and hazards

| Hazard | Cause | Mitigation | Verification |
|---|---|---|---|
| User acts on wrong trend | Time/source lost or malformed | Preserve time precision and provenance; reject ambiguous conversion | Time and round-trip test vectors |
| User believes data was saved | Partial write or false success | Atomic transactions and authenticated post-write readback | Fault injection |
| User loses all records | Destructive migration or key replacement | No destructive migration; explicit key recovery state | Migration/key invalidation tests |
| Sensitive data leaks | Plaintext artifacts, logs, or automatic backup | Authenticated encryption, allow-listed diagnostics, backup exclusion | Artifact and backup tests |
| Backup omits needed data | Silent serialization or category mismatch | Pre/post counts, authenticated manifest, abort on serialization error | Contract tests |
| Restore overwrites newer data | Identity conflict silently resolved | Preview and explicit per-conflict policy | Conflict tests |
| User cannot recover backup | Forgotten passphrase | Clear warning and confirmation; no insecure recovery mechanism | UX/content review |

Residual risk and release acceptance require named privacy and security owner
approval.

## Security and abuse cases
- A device-storage reader must not recover plaintext wellness data from supported
  persisted artifacts.
- A malicious backup must not cause path traversal, unbounded allocation, entity
  expansion, algorithm downgrade, or partial database mutation.
- A guessed backup passphrase must be made materially expensive by an approved,
  benchmark-tested KDF; attempts must not reveal whether individual records exist.
- A document provider may fail, stall, truncate, or report misleading capacity;
  success requires reopening the selected URI, verifying the expected persisted
  length, authenticating the complete container, and validating its manifest and
  category counts.
- A compromised app process is outside complete protection, but non-exportable keys,
  minimal key authorization, no plaintext logging, and bounded temporary data
  reduce impact.
- Rooted or otherwise compromised devices require an honest limitation statement;
  the app must not claim absolute protection.

## Analytics and observability
No remote analytics are required for this foundation. If added later, a separate
approved requirement must define an allow list and consent. Local operational
events are limited to those in `PH-FOUND-009`. Sensitive values, free text,
passphrases, keys, document URIs, external record IDs, and local record IDs must
never be emitted remotely.

## Acceptance and release evidence
Release requires:
1. Traceability from every `PH-FOUND` requirement and hazard to automated tests and
   review evidence.
2. Accepted persistence/encryption and backup-container ADRs.
3. Security and privacy review of storage artifacts, cryptography, backup rules,
   document-provider behavior, deletion, and diagnostics.
4. Accessibility review with TalkBack, large text, switch/keyboard navigation, and
   non-color status communication on representative devices.
5. Migration tests from every released schema version and restore tests for every
   supported backup-container version.
6. Published JSON Schema, backup compatibility policy, recovery guidance, privacy
   notice, and plain-language limitations.
7. Named accountable owners and documented regional release approval.

## Current design references
These references establish constraints, not proof of compliance. Versions and
applicability must be rechecked during architecture and release review.

- Android Keystore system:
  <https://developer.android.com/privacy-and-security/keystore>
- Android Auto Backup:
  <https://developer.android.com/identity/data/autobackup>
- Android Storage Access Framework:
  <https://developer.android.com/training/data-storage/shared/documents-files>
- Android Room:
  <https://developer.android.com/training/data-storage/room>
- OWASP Password Storage Cheat Sheet, for passphrase KDF selection:
  <https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html>
