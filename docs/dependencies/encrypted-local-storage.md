# Encrypted local-storage dependencies

Pinned for the encrypted-storage bootstrap:

| Dependency | Version | Minimum Android | License | Selection evidence |
|---|---:|---:|---|---|
| AndroidX Room | 2.8.4 | API 23 | Apache-2.0 | Current stable Room release; project minimum remains API 28. |
| AndroidX SQLite | 2.6.2 | API 23 | Apache-2.0 | Version used by both Room 2.8.4 and SQLCipher Android 4.17.0. |
| SQLCipher for Android | 4.17.0 | API 23 | BSD-3-Clause | Current maintained `net.zetetic:sqlcipher-android` release; the deprecated `android-database-sqlcipher` artifact is not used. |
| Kotlin Symbol Processing | 2.3.11 | Build-time only | Apache-2.0 | Current stable KSP plugin used only for Room code generation. |

The application minimum is API 28. StrongBox preference uses API 28 APIs and
falls back to a non-StrongBox Android Keystore AES key when StrongBox cannot
provide the requested AES-256-GCM key.

The packaged SQLCipher `arm64-v8a` and `x86_64` ELF load segments are aligned to
16,384 bytes, and the debug APK passes Build Tools 36 `zipalign -P 16`.
SQLCipher documents 16 KB support from 4.6.1 onward; 4.17.0 is a later release.

Permanent per-record deletion enables SQLite/SQLCipher `secure_delete` on every
database connection. The logical delete transaction also writes a singleton,
non-identifying pending-cleanup marker. The repository reports completion only after
a successful truncating WAL checkpoint and an atomic marker-clear/completion-audit
transaction. A failed checkpoint leaves the marker durable across restart so startup
maintenance can call `retryPendingSecureCleanup()` without retaining a deleted record
identifier or value. A numeric completed-generation watermark lets delayed concurrent
deletions prove that an equal or newer checkpoint already completed without clearing
newer pending work.

Instrumented coverage checks the pragma, cascade removal, durable retry, WAL
truncation, and known-seed absence from app-managed encrypted artifacts. Release
evidence still requires this residue test on representative physical devices; the
encrypted-artifact scan is practical regression evidence, not a forensic erasure
guarantee for flash media.
