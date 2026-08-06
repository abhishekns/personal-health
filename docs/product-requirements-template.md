# Product Requirement Template

## Metadata
- Requirement set:
- Version/status:
- Owner/approvers:
- Jurisdictions:
- Target release:
- Related ADRs, risks, designs, and dependencies:

## Problem and user value
Describe the user problem, affected users, frequency, consequences, current workaround, and measurable outcome.

## Scope
### Included
### Excluded
### Assumptions
### Open decisions

## Classification
- Feature class: wellness / personal record / administrative / clinical decision support / potentially regulated.
- Clinical-safety level and rationale:
- Privacy sensitivity and data categories:
- Security impact:
- Accessibility impact:
- Interoperability impact:

## Personas and journeys
Include primary user, caregiver/dependent, clinician/provider interaction when applicable, low-connectivity user, and user with accessibility needs.

## Functional requirements
Use stable IDs: `PH-<DOMAIN>-<NNN>`.

Each requirement must state:
- Shall statement.
- Rationale/user value.
- Preconditions and trigger.
- Inputs, validation, units, and provenance.
- Main flow and alternative/failure flows.
- Authorization and consent.
- Output and audit event.
- Acceptance criteria.
- Tests/evidence.

## Non-functional requirements
Quantify privacy, security, safety, accessibility, performance, availability, offline behavior, localization, interoperability, observability, maintainability, retention, deletion, recovery, and support diagnostics.

## Data dictionary
For each field: meaning, type, required/optional, cardinality, unit, code system, source, validation, sensitivity, retention, provenance, and whether it can be corrected/deleted/exported/shared.

## UX specification
Information architecture, content, layouts, state model, accessibility semantics, localization, privacy surfaces, destructive actions, and prototypes.

## Privacy and consent
Purpose, lawful/approved basis, data minimization, permissions, recipients/processors, regions, retention, sharing, revocation, user rights, and breach implications.

## Safety and hazards
Hazard, cause, affected user, severity, likelihood, detectability, mitigation, residual risk, verification, owner, and approval.

## Security and abuse cases
Threats, misuse, fraud, unauthorized access, poisoning/manipulation, leakage, availability, and mitigations.

## Analytics and observability
Allow-listed event names and properties only. Explicitly list sensitive fields that must never be emitted.

## Acceptance and release evidence
Trace every requirement and risk control to tests, review artifacts, validation evidence, migration/rollback, documentation, monitoring, and approval.
