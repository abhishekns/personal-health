# Hydration Recording Requirements

## Metadata
- Requirement set: Manual hydration recording
- Identifier prefix: `PH-HYDR`
- Version/status: 1.0 / Released for the first user-facing MVP
- Depends on: `local-wellness-record-foundation.md`
- Intended user: An adult recording only their own consumer wellness information

## Intended use and boundaries
The hydration category records user-entered fluid volume without interpreting it.
It does not set or recommend fluid targets, diagnose hydration state, label an entry
as healthy or unhealthy, or provide clinical or emergency advice.

This release includes manual entry, local viewing, correction history,
entered-in-error status, permanent deletion, and category-selective encrypted
backup and restore. It excludes reminders, Health Connect, networking, analytics,
automated imports, trends, goals, and personalized advice.

## Released record contract

| Field | Required | Released rule |
|---|---:|---|
| `volumeMicroliters` | Yes | Canonical integer volume from 1,000 through 10,000,000 microliters (1 through 10,000 mL). |
| `estimated` | Yes | User-controlled uncertainty marker; `true` means the volume is an estimate, not that it is unsafe or inaccurate. |
| `note` | No | Trimmed user text of 1 through 120 Unicode characters when present. Stored only in encrypted record payloads and selected encrypted backups. |
| occurrence time | Yes | Local date and minute plus the offset selected at entry. The normalized instant is derived only from that unambiguous pair. |
| provenance | Yes | Original source is `MANUAL`; first acquisition method is `MANUAL_ENTRY`. The originally entered decimal and unit are retained. |

Schema identity is record type `hydration` and schema version `1`. Backup category
identity is `hydration`.

## Supported input units and conversion
- Milliliters (`mL`): canonical microliters = input multiplied by 1,000.
- US fluid ounces (`US fl oz`): one US fluid ounce is exactly 29.5735295625 mL;
  canonical microliters are rounded once to the nearest microliter using half-up
  rounding.

Input is a finite positive decimal using the current locale's decimal separator.
After conversion, the canonical value must be within the released range. Storage,
comparison, persistence, and backup use only canonical integer microliters.
Presentation may be locale-aware and rounded for display, while detail views retain
the entered unit/value through provenance.

## Validation
- Missing, malformed, non-finite, zero, negative, or out-of-range volume is rejected
  without persistence.
- A converted result below 1 mL or above 10,000 mL is rejected.
- Unsupported units are rejected rather than inferred.
- A note containing only whitespace is treated as absent. A longer note is rejected.
- Occurrence date/time must parse as a real local minute and include a valid UTC
  offset from -18:00 through +18:00.
- Validation language states technical constraints only. It does not characterize
  a volume as normal, abnormal, safe, dangerous, recommended, or insufficient.

## Lifecycle
- Create commits the envelope, typed payload, manual provenance, first revision, and
  metadata-only audit event atomically.
- Correction requires an explicit reason, identifies changed fields, preserves prior
  revisions, and uses optimistic concurrency. Volume, estimate marker, note, and
  occurrence time are correctable.
- Entered-in-error is reversible and remains visible from record detail with a
  non-color-only status label.
- Permanent deletion requires explicit confirmation and removes the record,
  payload, provenance, and revision history using the foundation's verified secure
  cleanup semantics.
- Backup and restore use the released hydration category, exact payload validation,
  complete revision/provenance mapping, authenticated persisted-document
  verification, preview, explicit category selection, conflict policy, and atomic
  publication.

## Privacy, accessibility, and failure behavior
Hydration values, notes, timestamps, document locations, passphrases, and stable
record identifiers must not enter logs, analytics, notifications, saved instance
state, or error text. All core manual behavior works offline. Controls have
localizable labels and at least 48 dp targets; status and errors are expressed in
text; layouts support text scaling and RTL. Failed mutations retain prior durable
state and never show success.
