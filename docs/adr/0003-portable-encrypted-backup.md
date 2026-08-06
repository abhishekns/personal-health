# ADR-0003: Passphrase-encrypted JSON and ZIP backup via document providers

- Status: proposed
- Date: 2026-08-06
- Decision owners: Security, privacy, data, and engineering owners
- Related requirements/risks: `PH-FOUND-010` through `PH-FOUND-014`; user control,
  provider disclosure, weak passphrases, tampering, data omission, restore
  conflicts, and parser abuse

## Context
Users need a portable backup without an app account or app-managed cloud. They may
save it to a provider they already control, such as their own Google Drive. The
app must not receive provider credentials or silently back up all categories.
Android automatic backup cannot provide the required category selection,
passphrase portability, preview, or provider choice.

## Decision drivers
- Explicit user initiation and category-level selection.
- Provider-neutral use of the Android system document picker.
- Confidentiality from the selected provider and anyone obtaining the file.
- Authenticated, versioned, forward-migratable content.
- Streaming export for bounded memory use.
- Restore validation before any existing data changes.
- Human-portable passphrase with no app/server recovery copy.

## Options considered

### Android automatic backup
Low implementation effort but insufficiently granular, tied to platform behavior,
and unable to provide a portable user-held encrypted artifact.

### Direct Google Drive API integration
Could support scheduled backup but requires Google identity, network permissions,
provider credentials, API maintenance, and a provider-specific privacy boundary.
It conflicts with the provider-neutral, no-account MVP.

### Plain JSON/CSV through the document picker
Portable and simple, but exposes highly sensitive data to the provider and anyone
with file access.

### Passphrase-encrypted ZIP containing versioned JSON
Provider-neutral, inspectable after user decryption, and compatible with
category-level files. It requires careful cryptography, passphrase guidance,
bounded parsing, compatibility policy, and explicit conflict handling.

## Decision
Use Android Storage Access Framework `ACTION_CREATE_DOCUMENT` and
`ACTION_OPEN_DOCUMENT`. A user may choose any compatible provider surfaced by
Android, including their own Google Drive. The app does not integrate with Google
Drive APIs and does not receive Google credentials.

Create a `.phbackup` binary container with a bounded authenticated header and an
AES-256-GCM encrypted ZIP payload. The ZIP contains `manifest.json`, versioned JSON
Schemas, and one JSON file per selected category. The header records the container
version, cipher, KDF, KDF parameters, random salt, and random 96-bit nonce. The
header is associated data and therefore cannot be modified undetected.

Derive the 256-bit encryption key with Argon2id. Initial parameters must not be
weaker than then-current OWASP guidance (at the time of this decision: 19 MiB
memory, 2 iterations, parallelism 1) and must be benchmarked on the approved
minimum device profile. A fresh cryptographic salt and nonce are required for every
backup.

Encryption streams directly to the selected provider. After closing the output, the
app reopens the selected URI, verifies the expected container length, authenticates
the complete persisted container, and validates its manifest and category counts
before reporting success. Inability to reopen or fully verify the document is a
failed backup. On restore, authenticated decryption completes into app-private
no-backup temporary storage before any ZIP or JSON parsing. Restore enforces
configured input, expansion, entry, depth, string, and record-count limits;
validates schema and versions; previews categories and conflicts; and only then
applies atomic database transactions.

The passphrase is never persisted, logged, sent, included in the file, or copied
automatically. There is no recovery bypass. UI content must explain that losing the
passphrase makes the backup unrecoverable and that deleting local app data does not
delete files already saved to Google Drive or another provider.

## Consequences
- Users retain control of provider and file location without granting broad
  storage permission.
- The provider sees filename, size, time, account metadata, and access activity,
  but not encrypted wellness content.
- Passphrase strength and user retention are usability risks.
- GCM verification means restore must stage plaintext privately before parsing; it
  cannot stream records directly into the database.
- Format compatibility, JSON Schema, golden files, and cryptographic test vectors
  become release artifacts.
- Scheduled backups are not supported. A future design must separately address
  persisted URI permissions, passphrase/key handling, user awareness, failures, and
  provider retention.

## Verification
- Identical datasets encrypted twice produce different ciphertext.
- Wrong passphrase, changed header, changed ciphertext, truncation, and appended
  data fail before parsing or database mutation.
- A provider-side truncated or incomplete write fails authenticated readback and is
  not reported as a completed backup.
- Unselected categories and excluded indexes do not appear in decrypted content.
- Round-trip tests preserve all selected values, time semantics, provenance,
  revisions, and Unicode text without display rounding.
- Malicious ZIP and JSON corpora cannot escape staging, allocate beyond limits, or
  partially mutate the database.
- Google Drive and at least one local document provider are tested through the
  system picker; cancellation, offline provider, quota, truncation, and low-space
  behavior are covered.
- Accessibility testing covers category selection, passphrase confirmation,
  progress, errors, preview, conflicts, and success.

## Review/expiry
Review before implementation after a cryptographic prototype, before public
release, on any format/algorithm/KDF change, when OWASP guidance changes, and at
least annually.
