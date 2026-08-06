# Product Discovery: Personal Wellness Android App

## Status
- Version: 0.1
- State: Draft for owner review
- Target: MVP
- Initial market: Global consumer release
- Supported users: Adults aged 18 or older managing only their own data

## Product vision
Provide a private, local-first Android app that helps adults record and understand
nutrition, hydration, physical activity, sleep, and body measurements without
turning wellness trends into diagnoses or treatment advice.

## Intended use and claims
The product is a consumer wellness tracker. It may:
- Record user-entered wellness data.
- Read selected activity, sleep, and measurement data from Android Health Connect.
- Show transparent summaries, trends, and data-completeness indicators.
- Offer explainable, low-risk wellness suggestions and educational content that
  users can dismiss, disable, or replace with non-personalized content.

The product must not:
- Diagnose, treat, cure, mitigate, or prevent disease.
- Interpret a value as clinically normal or abnormal.
- Provide medication, dosing, emergency, or treatment instructions.
- Perform generative triage or claim continuous monitoring.
- Present correlation as causation.

Any future feature that changes these boundaries requires a new intended-use
review, clinical-safety assessment, regulatory assessment, and approved
requirements.

## MVP outcomes
1. Users can privately track meals, hydration, activity, sleep, and selected body
   measurements.
2. Users can import only explicitly authorized Health Connect data types and can
   revoke access without losing manually entered data.
3. Users can understand where each value came from and whether a trend has missing
   or mixed-source data.
4. Users can use all core manual tracking features offline.
5. Users can disable personalized suggestions while retaining tracking and generic
   educational content.

## MVP scope

### Included
- Native Android app built with Kotlin and Jetpack Compose.
- Local structured storage with Room.
- Encryption design using Android Keystore-backed keys and encrypted storage
  appropriate to each data type; exact library choices require architecture review.
- Manual entry, edit, correction, deletion, and export for in-scope wellness data.
- Nutrition and hydration logging with configurable units and uncertainty.
- Activity and workout logging.
- Sleep-session and subjective sleep-quality logging.
- Body measurements limited initially to weight, waist circumference, resting
  heart rate, and blood pressure.
- Health Connect read integration for approved activity, sleep, and measurement
  data types, with type-by-type permission controls.
- Accessible summaries and charts with non-visual equivalents.
- Explainable, rule-based, low-risk personalization with opt-out and generic
  fallback.
- User-controlled units, locale, timezone, reminders, quiet hours, and sensitive
  notification content.
- In-app export and full local-data deletion.

### Deferred
- Accounts, cloud synchronization, cross-device backup, and web or iOS clients.
- Household, dependent, caregiver, clinician, or coach access.
- Apple Health, FHIR/SMART, ABDM/ABHA, medical-device, and provider integrations.
- Medication, condition, allergy, immunization, lab, imaging, encounter, and care
  plan management.
- Barcode, OCR, photo recognition, restaurant databases, and licensed nutrient
  databases.
- AI-generated recommendations or conversational assistant.
- Clinically reviewed alerts or condition-specific programs.

### Prohibited for the MVP
- Advertising trackers or sale/use of health data for advertising.
- Employer or insurer access to individual health data.
- Clinical diagnosis, treatment recommendations, dosing advice, or emergency
  triage.
- Hidden engagement scoring, punitive streaks, or unsafe calorie, weight, fluid,
  exercise, or sleep targets.
- Training third-party models on user health data.

## Product principles
- **Local-first:** Core use does not require an account or network connection.
- **Explicit permission:** Health Connect access is requested by data type and only
  when the user invokes the relevant feature.
- **Provenance before interpretation:** Every imported or calculated value retains
  its source and transformation details.
- **Neutral presentation:** Missing goals or entries are not framed as failure.
- **User control:** Suggestions, reminders, imports, and data sharing are optional
  and reversible.
- **Safe uncertainty:** Missing, stale, conflicting, or implausible data is shown
  rather than silently normalized.

## Initial personas
- An adult who manually tracks a small number of daily wellness behaviors.
- An Android wearable user who wants Health Connect data consolidated with manual
  notes.
- A privacy-conscious user who does not want an account or cloud copy.
- A user relying on large text, screen reader, switch/keyboard navigation, reduced
  motion, or non-visual chart summaries.
- A user with intermittent connectivity who expects complete offline tracking.

## Success measures
Metrics must be computed on-device for the MVP unless a separately approved,
privacy-preserving telemetry requirement is added.

- At least 95% of supported manual entries can be completed offline without data
  loss in release testing.
- Health Connect imports preserve source, timestamp, timezone offset, and record ID
  for 100% of supported imported records.
- Export contains 100% of in-scope user data and provenance represented by the
  released schema.
- Accessibility checks cover every core flow against WCAG 2.2 AA-equivalent Android
  guidance and real assistive technology.
- No wellness suggestion is shown without its inputs, rule/version, rationale, and
  a way to disable personalization.

Engagement time, streak length, and notification click-through are not primary
success measures.

## Architecture constraints
- Kotlin, Jetpack Compose, Room, and Android Keystore are the approved baseline.
- Domain logic must not depend directly on Android UI or Health Connect APIs.
- Imported and manually entered records must remain distinguishable.
- Health Connect records must be idempotently imported and reconciled without
  silently merging conflicting records.
- Sensitive values and free text must not enter logs, crash reports, or analytics.
- Schema migrations, export compatibility, and deletion behavior require tests.

## Governance and release gates
The following named people must be assigned before public release:
- Product owner
- Privacy owner
- Security owner
- Accessibility owner
- Data steward
- Incident owner
- Clinical-safety reviewer for personalization boundaries and content

A global release remains a rollout goal, not evidence of universal compliance.
Before distribution in a country or app-store region, the owners must document
applicable privacy, consumer-protection, health-data, accessibility, and store
requirements. Features may be region-gated when requirements differ.

## Open decisions
- Minimum supported Android API level and device matrix.
- Exact Health Connect record types included in the first release.
- Nutrition data source and licensing strategy.
- Export format, encryption, and safe destination handling.
- Backup exclusion or opt-in encrypted backup behavior.
- Rules, evidence sources, review cadence, and expiry for personalized suggestions.
- Country rollout sequence, supported languages, and local emergency/help content.
- Performance, storage, battery, reliability, and recovery budgets.

## Next approved discovery step
Create requirements one bounded capability at a time. Start with the local wellness
record foundation: schema, provenance, encrypted persistence, correction, deletion,
export contract, and offline behavior. Health Connect and each wellness domain
depend on that foundation.
