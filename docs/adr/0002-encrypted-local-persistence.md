# ADR-0002: Room with SQLCipher and a Keystore-wrapped database key

- Status: proposed
- Date: 2026-08-06
- Decision owners: Security and engineering owners
- Related requirements/risks: `PH-FOUND-005`, `PH-FOUND-006`,
  `PH-FOUND-013` through `PH-FOUND-015`; offline database disclosure, key loss,
  partial writes, and destructive migration

## Context
Room provides typed queries and migrations but Android SQLite does not encrypt
database, journal, or index content at rest. Keystore protects keys and performs
cryptographic operations; it is not a database. The app needs encrypted structured
queries while supporting API 28.

## Decision drivers
- Encrypt records, provenance, revisions, audit, and indexes.
- Preserve Room compile-time query and migration support.
- Keep the database key random, non-user-derived, and absent from backups.
- Support API 28 and current Play Store native-library requirements.
- Fail visibly when a key is unavailable or invalidated.
- Avoid deprecated libraries.

## Options considered

### Plain Room database relying on Android file encryption
Simple but does not meet the app-level at-rest requirement or protect copied app
artifacts independently of device storage encryption.

### Field-level encryption above Room
Avoids a native database dependency, but complicates queries, indexes, migrations,
and type safety. Missing one field or auxiliary table can leak data.

### Room over maintained SQLCipher with wrapped random key
Encrypts the database and its indexes while retaining Room. It adds a native
dependency, binary size, startup cost, ABI/page-size verification, and key
lifecycle complexity.

## Decision
Use Room with the maintained `net.zetetic:sqlcipher-android` Room
`SupportOpenHelperFactory`. Do not use deprecated
`net.zetetic:android-database-sqlcipher`.

Generate a random 256-bit database key. Encrypt that key with an AES-256-GCM
Keystore key using a fresh 96-bit nonce and fixed versioned metadata as associated
data. Store only the wrapped key, nonce, tag, and format version in
`noBackupFilesDir`. Place the database and all related files under explicit backup
exclusion rules.

Prefer StrongBox when available, fall back to hardware-backed TEE, and support the
platform Keystore implementation when neither is available. Record the security
level for local diagnostics without treating it as clinical or compliance status.

Disable SQLCipher logging in release builds. Clear controllable database-key byte
arrays after use. Use Room transactions, foreign keys, and explicit migrations;
destructive migration is prohibited.

## Consequences
- Copied database artifacts do not reveal plaintext without both wrapped key
  material and access to the device Keystore key.
- A compromised running app process can still request decryption; this does not
  provide protection from a fully compromised device.
- Keystore invalidation can make the database unavailable. The app must enter an
  explicit recovery state and may offer deletion or restore from a user backup; it
  must not replace the key silently.
- Native dependency updates require ABI, 16 KB page-size, startup, vulnerability,
  license, and migration checks.
- Database export must operate through domain repositories, never by copying the
  SQLCipher file.

## Verification
- Seeded values are absent from database, WAL/journal, shared memory, wrapped-key,
  temporary, and backup artifacts under forensic string inspection.
- Wrong keys and modified ciphertext fail closed.
- API 28 and current supported devices cover software Keystore, TEE, and StrongBox
  paths where available.
- Android backup/restore transfers no database, wrapped key, Keystore key, or
  plaintext temporary data.
- Every migration path runs against encrypted golden databases.
- Dependency scanning confirms the maintained SQLCipher artifact and required
  native page-size support.

## Review/expiry
Review before first public release, every SQLCipher major upgrade, any Keystore or
Room storage change, and annually for cryptographic and platform guidance.

