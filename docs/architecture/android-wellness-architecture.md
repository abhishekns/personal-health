# Android Wellness MVP Architecture

## Status and scope
- Status: Proposed
- Date: 2026-08-06
- Minimum Android version: Android 9 / API 28
- UI: Kotlin and Jetpack Compose
- Persistence: Room over SQLCipher
- Device key protection: Android Keystore
- Related requirements:
  [`../requirements/local-wellness-record-foundation.md`](../requirements/local-wellness-record-foundation.md)
- Related decisions:
  [ADR-0001](../adr/0001-android-application-architecture.md),
  [ADR-0002](../adr/0002-encrypted-local-persistence.md), and
  [ADR-0003](../adr/0003-portable-encrypted-backup.md)

This design establishes the foundation and boundaries for later nutrition,
hydration, activity, sleep, body-measurement, Health Connect, trend, suggestion,
and reminder slices. It does not approve those capabilities without their own
requirements.

## Quality drivers
1. Core tracking works without an account, server, or network.
2. Wellness values, provenance, and audit data are encrypted at rest.
3. Manual, imported, restored, and calculated data remain distinguishable.
4. Every write, correction, deletion, migration, backup, and restore fails
   atomically and visibly.
5. Domain behavior is testable without Android framework, Room, SQLCipher,
   Keystore, Health Connect, or Compose.
6. Backup is explicit, category-selective, portable, and stored only at a location
   the user chooses, such as their own Google Drive.
7. Accessibility, localization, privacy, and neutral wellness language are part of
   each feature rather than adapters added later.

## System context

```mermaid
flowchart LR
    User[Adult app user]
    App[Personal wellness Android app]
    HC[Android Health Connect]
    Picker[Android document picker]
    Provider[User-selected provider<br/>e.g. user's Google Drive]
    OS[Android Keystore]

    User -->|manual entries and choices| App
    App -->|accessible local views| User
    HC -->|explicitly permitted reads| App
    App -->|cryptographic operations| OS
    App -->|create/open document intent| Picker
    Picker -->|user-selected URI| App
    App -->|encrypted backup only| Provider
```

There is no application backend in the MVP. The document provider and Health
Connect are separate trust domains controlled by Android and the user.

## Layered architecture

```mermaid
flowchart TD
    UI[Compose screens]
    VM[ViewModels and immutable UI state]
    UC[Use cases]
    Domain[Domain models, policies, validation]
    Repo[Repository interfaces]
    Local[Encrypted local repository]
    Backup[Backup and restore adapter]
    Health[Health Connect adapter]
    Room[Room DAOs]
    Cipher[SQLCipher]
    Keys[Keystore key manager]
    SAF[Storage Access Framework]

    UI --> VM --> UC --> Domain
    UC --> Repo
    Repo --> Local
    Repo --> Backup
    Repo --> Health
    Local --> Room --> Cipher
    Local --> Keys
    Backup --> Keys
    Backup --> SAF
```

Dependencies point inward. Domain and use-case modules contain no Android types.
Adapters translate framework records, database entities, and document URIs at the
edge.

## Gradle module plan

| Module | Responsibility | May depend on |
|---|---|---|
| `:app` | Application wiring, navigation, dependency graph, manifest | Feature and platform modules |
| `:core:model` | Record envelope, value objects, time, source, status | Kotlin standard library |
| `:core:domain` | Validation, correction, deletion, conflict and selection policies | `:core:model` |
| `:core:data` | Repository interfaces and transaction-oriented use cases | `:core:model`, `:core:domain` |
| `:core:database` | Room schema, DAOs, SQLCipher setup, migrations | Core modules, Room, SQLCipher |
| `:core:security` | Keystore wrapping, key states, secure random, zeroization boundaries | Android Keystore APIs |
| `:core:backup` | JSON schema mapping, ZIP, encryption, SAF adapter, restore validation | Core modules, security adapter |
| `:core:designsystem` | Compose theme and accessible reusable components | Compose only |
| `:core:testing` | Builders, fakes, fixed clock, property generators | Test configurations only |
| `:feature:settings` | Privacy, backup/restore, deletion, units, locale preferences | Core modules |
| `:feature:<domain>` | One bounded wellness domain per approved requirement set | Core modules |
| `:integration:healthconnect` | Permission, availability, read and reconciliation adapter | Core modules, Health Connect SDK |

Feature modules do not access DAOs, Keystore, Health Connect, or `ContentResolver`
directly. `:app` owns production dependency construction; tests inject fakes.

## Core domain model

The persisted model separates an immutable record identity from versioned content:

```text
WellnessRecord
  recordId
  recordType
  schemaVersion
  status
  eventTime
  source
  currentRevision

RecordRevision
  revisionId
  recordId
  revisionNumber
  payload
  changedFields
  createdAt
  changeReason
```

- `recordId` is generated as UUIDv7 if the chosen Kotlin implementation passes
  monotonicity and collision tests; otherwise use random UUIDv4. External IDs never
  become local primary keys.
- Domain payloads are sealed types, not untyped maps.
- Time is represented by explicit `Instant`, `LocalDate`, and offset-aware value
  objects. Date-only values are not converted to midnight.
- Values use canonical storage units selected by each domain requirement while
  retaining original value/unit provenance.
- `entered-in-error` is a reversible status. Permanent deletion removes the record
  and its revisions transactionally.
- Audit events contain operation metadata only and never embed domain payloads.

## Data flow

### Create or correct a record
1. Compose emits an intent to its ViewModel.
2. The ViewModel calls a use case with domain values, not database entities.
3. Domain validation returns either typed field errors or a validated command.
4. The repository starts one database transaction.
5. The repository writes the record/revision and metadata-only audit event.
6. Only a durable commit updates the observed `Flow`.
7. The ViewModel maps the result to accessible immutable UI state.

### Import from Health Connect
1. The integration checks SDK and feature availability.
2. The user grants only the requested read permissions by data type.
3. The adapter maps Health Connect records to domain import candidates while
   preserving source package, external ID/version, time, zone offset, and original
   values.
4. Domain validation and reconciliation run before persistence.
5. A unique source key makes import idempotent.
6. Revoking permission stops future reads but does not silently delete prior local
   imports. Deletion behavior requires the Health Connect requirement set.

### Backup
1. The user selects categories and sees record counts.
2. The app validates and confirms a passphrase.
3. Android's `ACTION_CREATE_DOCUMENT` lets the user choose a provider and location,
   including their own Google Drive when its provider is installed.
4. A consistent read transaction supplies one category at a time. Versioned JSON is
   streamed into bounded app-private no-backup staging, then the staged ZIP is
   streamed to the selected document through authenticated encryption.
5. After the provider output closes, the app reopens the selected URI, verifies the
   expected container length, and streams authenticated decryption into separate
   bounded no-backup staging.
6. Only after the tag succeeds does the app parse one ZIP entry at a time and
   validate the header, manifest, category selection, counts, and schemas before
   reporting success.

### Restore
1. `ACTION_OPEN_DOCUMENT` returns a user-selected backup URI.
2. The app validates the bounded header and derives the decryption key.
3. Authenticated decryption writes only to an app-private no-backup temporary file.
4. The app does not parse plaintext until authentication succeeds.
5. ZIP limits, JSON Schema, versions, values, and counts are validated.
6. The user previews categories and resolves identity conflicts.
7. Atomic database batches restore records; decrypted temporary data is removed
   after success, failure, cancellation, or process recovery.

## Persistence design

Room remains the schema and DAO layer. The maintained
`net.zetetic:sqlcipher-android` library provides the Room open-helper and encrypted
SQLite implementation. The deprecated `android-database-sqlcipher` artifact is
prohibited.

The initial schema separates:
- Current record envelope.
- Typed domain tables keyed by `recordId`.
- Immutable revisions.
- Source/external identity.
- Transformation steps.
- Metadata-only audit events.
- Schema and integrity metadata.

Foreign keys are enabled and enforced. All logical changes use Room
`withTransaction`. Destructive migration is prohibited. Search indexes containing
wellness values are inside the encrypted database, not external files.

The database, wrapped database key, temporary plaintext, and restore staging are
placed in directories explicitly excluded from Android cloud and device-to-device
backup. SQLCipher logging is disabled in release builds and verified not to contain
queries or values in debug builds.

## Key hierarchy

```mermaid
flowchart TD
    RNG[SecureRandom]
    DBK[Random 256-bit database key]
    KEK[Non-exportable Keystore AES key]
    Wrapped[Wrapped database key<br/>nonce + ciphertext + tag]
    DB[SQLCipher database]

    RNG --> DBK
    KEK -->|AES-256-GCM wraps| Wrapped
    DBK --> DB
```

- A Keystore key encrypts a random database key; it does not derive the database
  key from device identifiers or user input.
- The wrapping nonce is fresh and random. Fixed format/version data is authenticated
  as associated data.
- Plain database key bytes exist only while opening the database and are cleared on
  every controllable path.
- Hardware-backed Keystore is recorded when available but is not mandatory for API
  28 support. StrongBox is a preference with a safe TEE fallback.
- Key invalidation is a blocking recovery state, never interpreted as an empty
  database.

## Backup container

The file extension is `.phbackup`; MIME type is
`application/vnd.personal-health.backup`. The format is:

```text
bounded binary header
  magic: PHBK
  container version
  KDF identifier and parameters
  random salt
  cipher identifier
  random nonce
  encrypted payload length when available

AES-256-GCM ciphertext
  ZIP stream
    manifest.json
    schema/*.schema.json
    data/<category>.json
```

The header is authenticated as AES-GCM associated data. Argon2id derives a 256-bit
key from the user passphrase and a unique salt. Initial parameters must meet or
exceed the then-current OWASP minimum and be benchmarked on the minimum supported
device without weakening the published floor. The complete algorithm suite and
parameters are stored in the header for cryptographic agility.

Export uses streaming encryption, then reopens the selected URI and authenticates
the persisted container before reporting success. Readback must verify the expected
container length and persisted manifest/category counts; inability to reopen or
fully verify the document is a failed backup. Restore writes decrypted bytes to
no-backup temporary storage and does not parse or expose them until the final GCM
tag is verified. The maximum accepted encrypted size, expanded ZIP size, entry
count, per-entry size, nesting, JSON depth, string length, and record count are
fixed release configuration and checked before allocation or database mutation.

## Security boundaries

| Boundary | Threat | Control |
|---|---|---|
| UI to domain | Unvalidated or misleading input | Typed commands and field validation |
| Domain to database | Partial writes or payload leakage | Repository transactions and encrypted database |
| App storage to device reader | Offline plaintext recovery | SQLCipher and Keystore-wrapped random key |
| App to Health Connect | Excessive permissions or source loss | Per-type read permission and adapter allow list |
| App to document provider | Provider observes content or truncates writes | Passphrase encryption and authenticated persisted-document readback |
| Backup to restore parser | Tampering, zip bomb, downgrade | AEAD, bounded parser, strict versions and schemas |
| Diagnostics boundary | Health data in logs/support | Compile-time event allow list and redaction tests |

No exported Android component may expose wellness data. Activities, services,
receivers, and providers are non-exported unless a platform contract requires an
explicit exported component, such as the Health Connect rationale activity; those
components expose static policy content only.

## Privacy architecture
- No account, advertising SDK, remote analytics, or application backend.
- Cleartext network traffic is disabled. Foundation features require no network
  permission.
- Health Connect and backup are separate, just-in-time user choices.
- Backup destinations are not remembered beyond the operation in the MVP.
- Android automatic backup excludes the database, keys, audit, indexes, and
  temporary files.
- Complete deletion closes database access, deletes database files and temporary
  data, removes wrapped and Keystore keys, and returns to first-run state.
- User-created backups remain under the user's chosen provider and are not deleted
  silently by the app.

## Accessibility architecture
- Compose components expose semantic labels, roles, states, headings, errors, and
  live progress.
- ViewModels provide text equivalents for visual state and charts.
- Navigation and state restoration do not depend on pointer input.
- Destructive confirmation, conflict resolution, and passphrase errors move focus
  to a concise summary and preserve user-entered non-secret state.
- Secret values can be revealed only through an explicitly labeled, reversible
  control and are never announced unexpectedly.

## Failure and recovery

| Failure | Required state |
|---|---|
| Validation rejected | No durable mutation; field input retained |
| Database full/write error | Prior transaction remains current |
| Keystore key unavailable | Locked recovery state; no replacement or false empty state |
| Migration failure | Prior readable store preserved where platform permits |
| Backup cancelled, interrupted, or fails readback verification | No completion record; incomplete provider file removed when possible |
| Wrong passphrase/tampered file | No database mutation; generic authentication failure |
| Restore process death | Existing database consistent; stale plaintext staging removed on next launch |
| Health Connect unavailable | Manual features remain fully usable |

## Verification strategy
- Pure Kotlin unit and property tests for value objects, validation, time,
  correction, category selection, conflicts, and limits.
- Room/SQLCipher instrumented tests for transactions, foreign keys, migrations,
  corruption, storage exhaustion, and artifact inspection.
- Keystore tests on API 28, current Android, TEE-only, StrongBox-capable, and key
  invalidation devices.
- Backup golden files, JSON Schema, round-trip, wrong-passphrase, tamper, persisted
  truncation/readback, zip-bomb, low-space, provider-failure, and compatibility
  tests.
- Compose UI and accessibility tests plus TalkBack, large text, keyboard/switch,
  contrast, and reduced-motion manual evidence.
- Health Connect fake-client contract tests and representative device integration
  tests after its requirement set is approved.
- Static checks for exported components, backup rules, cleartext traffic, secrets,
  dependencies, SBOM, and forbidden logging fields.

## Release sequence
1. Core model, domain policies, clocks, IDs, and fakes.
2. Keystore key lifecycle and encrypted empty Room database.
3. Generic record transaction, revision, status, audit, and migration path.
4. Category-selective JSON/ZIP serialization and encrypted backup.
5. Authenticated restore preview, conflict policy, and atomic restore.
6. Complete deletion, recovery states, diagnostics, and accessibility review.
7. One bounded domain vertical slice.
8. Health Connect only after approved type-specific requirements.

## Deferred decisions
- Exact library versions are selected at implementation time, pinned, and checked
  against current maintenance, license, vulnerabilities, API 28 support, and 16 KB
  page-size requirements.
- Package/application name, branding, supported locales, minimum device profile,
  and quantitative performance budgets.
- Optional app-entry biometric/device-credential lock.
- Scheduled backup. The MVP supports user-initiated backup only.
