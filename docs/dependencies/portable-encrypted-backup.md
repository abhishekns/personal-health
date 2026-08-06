# Portable encrypted backup dependencies

## Bouncy Castle `bcprov-jdk18on:1.83`

- Purpose: maintained Argon2id implementation (`Argon2BytesGenerator`) for deriving
  the 256-bit AES-GCM backup key. AES-GCM itself uses the Android/JCA platform
  provider.
- Version policy: pinned exactly to `1.83`; dynamic versions are prohibited.
- Compatibility: the selected API is pure Java, requires no native ABI, and is
  exercised by the `:core:backup` Android library whose minimum SDK is API 28.
- License: Bouncy Castle uses the permissive MIT license published with the project:
  <https://www.bouncycastle.org/licence.html>.
- Maintenance evidence: release and security notices are published by the Bouncy
  Castle project at <https://www.bouncycastle.org/download/bouncy-castle-java/>.
  Maven Central artifact:
  <https://central.sonatype.com/artifact/org.bouncycastle/bcprov-jdk18on/1.83>.
- Security review boundary: only the standard Argon2id v1.3 generator is used.
  Algorithm identifiers and parameters are authenticated in the PHBK header.
  Production construction enforces the documented OWASP floor (19 MiB memory,
  2 iterations, parallelism 1), and verification rejects weaker or unknown suites.
  Before any derivation, untrusted headers are also capped at the benchmark target
  ceiling of 64 MiB, 4 iterations, and parallelism 2. Creation readback requires
  parameters to exactly equal those used for that operation.

## Backup creation passphrases

Creation requires 12 through 256 Unicode code points and at least four distinct code
points. The UI/use-case layer is responsible for explicit confirmation before it
hands the mutable character array to the backup service. The creation factory copies
the validated secret into exclusive storage and immediately clears the caller's
array. The wrapper permits one atomic consumption, rejects closed or reused
instances, and clears its private copy after success, failure, or cancellation.
Passphrases are never persisted, logged, copied to the clipboard, placed in audit
events, or written into the file. Restore compatibility with historical valid containers is separate from this
creation-strength policy.

Review this dependency before every release, on any Bouncy Castle security advisory,
or when changing the container suite. Record the review date and replacement version
in the release security evidence.
