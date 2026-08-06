# Personal Health Requirements Coverage Matrix

This is the minimum discovery checklist. Each domain must be classified as **MVP**, **later**, **not applicable**, or **prohibited**, with rationale and owner. “Later” and “not applicable” are valid only when explicit; silence is a gap.

## 1. Product, users, and governance
- Vision, intended use, claims, target populations, age limits, jurisdictions, languages, and platforms.
- Wellness versus clinical/regulated boundaries for every capability.
- Product owner, clinical-safety owner, privacy owner, security owner, accessibility owner, data steward, and incident owner.
- Business model and conflicts: subscriptions, provider partnerships, research, employer/insurer use, and prohibition/controls for advertising or data monetization.
- Evidence/content governance, review cadence, expiry, versioning, and licensed-content management.
- Metrics and incentives reviewed for harmful behavior, exclusion, or discrimination.

## 2. Identity, profile, and household
- Account creation, authentication, passkeys/MFA, recovery, deactivation, deletion, and deceased-user handling.
- Demographics required for care or calculations, with optionality and inclusive values.
- Names, pronouns, preferred language, locale, units, timezone, accessibility preferences, and communication preferences.
- Multiple profiles, dependents, caregivers, guardianship, delegated access, temporary access, and revocation.
- Identity verification only when required; separate verified identity from preferred profile identity.
- Emergency profile and controlled lock-screen access, where supported.

## 3. Goals, preferences, and personalization
- User-defined health/wellness goals, priorities, constraints, motivations, schedule, and readiness.
- Clinical goals/care-plan goals kept distinct from app-generated wellness goals.
- Dietary pattern, culture, religion, budget, cooking access, allergies, intolerances, preferences, and exclusions.
- Activity limitations, disability, equipment, environment, pain, pregnancy/postpartum, and clinician restrictions.
- Notification frequency, quiet hours, channel, escalation, snooze, and opt-out.
- Personalization transparency, editability, reset, and non-AI fallback.

## 4. Nutrition and food
- Meal, snack, ingredient, recipe, portion, serving, time, location/context, and notes.
- Search, barcode, label/photo/OCR import, favorites, recipes, meal planning, grocery list, and batch entry.
- Macro/micronutrients, fiber, sodium, sugar, allergens, additives, hydration contribution, and data source/version.
- Regional foods, home-cooked foods, restaurant foods, custom foods, uncertain portions, and missing nutrient data.
- Dietary restrictions, allergy cross-contact warning boundaries, fasting patterns, and culturally appropriate guidance.
- Energy/nutrient targets with formula/source/version, user override, contraindications, and no unsafe restriction encouragement.
- Food-mood-symptom correlation framed as association, not causation.
- Eating-disorder-safe UX, neutral language, hidden calorie/weight options, and escalation boundaries.

## 5. Hydration
- Water and other beverages, amount/unit, caffeine, alcohol, electrolytes, source, time, and context.
- Personalized goals only with safe boundaries and contraindication handling.
- Climate, exercise, illness, pregnancy, and clinician-set fluid restrictions.
- Reminders, streak-free adherence, offline entry, and duplicate/device reconciliation.

## 6. Physical activity and exercise
- Steps, distance, active energy, sedentary time, floors, mobility, workouts, sport/type, duration, intensity, sets/reps/load, route, and device source.
- Warm-up, cooldown, perceived exertion, pain, symptoms, recovery, injury, and notes.
- Plans, progression, rest days, equipment, accessibility adaptations, and clinician restrictions.
- Manual/device/imported data reconciliation and duplicate workout handling.
- Unsafe progression, overtraining, heat/altitude, pregnancy, chronic conditions, and injury warning boundaries.
- Goals based on ability and preference; avoid punishment for missed activity.

## 7. Mobility, function, and rehabilitation
- Gait, balance, falls, walking speed, stairs, range of motion, activities of daily living, assistive devices, and functional goals.
- Rehabilitation exercises, prescribed plans, adherence, pain, precautions, and clinician-authored source.
- Fall events, context, injury, assistance required, and safe escalation.
- Accessibility and caregiver workflows.

## 8. Sleep and recovery
- Sleep sessions, stages where supplied, bedtime/wake time, latency, awakenings, naps, quality, schedule consistency, and source.
- Shift work, travel/jet lag, caregiving interruptions, sleep environment, caffeine/alcohol/exercise context.
- Snoring or breathing-related user observations without diagnosis.
- Sleep goals, reminders, wind-down routines, and device confidence limitations.
- Recovery/readiness scores with transparent formula, inputs, missing-data handling, and no medical claims.

## 9. Mental, emotional, and social wellbeing
- Mood, stress, anxiety, energy, focus, loneliness, mindfulness, journaling, triggers, coping activities, and social support.
- Validated questionnaires only with license, scoring/version, intended population, interpretation limits, and crisis pathway.
- Private/locked entries, export/sharing choices, and sensitive notification wording.
- Self-harm/crisis content: country-specific escalation, immediate-help presentation, no generative-only triage, and tested failure behavior.
- Avoid diagnosis, manipulative engagement, or emotionally exploitative notifications.

## 10. Lifestyle and habits
- Tobacco/nicotine, alcohol, caffeine, recreational substances, screen time, sedentary behavior, sunlight, oral health, hygiene, work patterns, and hobbies.
- Frequency, quantity, context, triggers, goals, lapses, harm-reduction framing, and privacy.
- Substance interactions or withdrawal guidance only from approved clinical content and within product classification.
- Environmental exposures: air quality, heat, allergens, noise, occupational hazards, and travel.

## 11. Body measurements and vital signs
- Height, weight, waist/other circumference, BMI as a calculated metric, body composition, temperature, heart rate, resting heart rate, rhythm annotations, respiratory rate, blood pressure, oxygen saturation, blood glucose, peak flow, and other supported measurements.
- Device/manual/clinical source, posture, site, cuff/device details, fasting/meal relation, exertion, symptoms, and measurement protocol.
- Units, precision, valid/implausible ranges, reference ranges supplied by source, trends, duplicate handling, and calibration metadata.
- No silent “normal” interpretation. Alerts require reviewed rules and stale/missing-data handling.

## 12. Symptoms, pain, and episodes
- Symptom identity, onset, duration, severity, location, quality, frequency, triggers, relieving/aggravating factors, associated symptoms, and free-text notes.
- Pain maps, scales, functional impact, interventions, and response.
- Episode grouping, recurrence, timeline, attachments, and shareable summary.
- Red-flag logic only when clinically approved; otherwise provide neutral documentation and seek-care guidance.

## 13. Conditions, diagnoses, and problem list
- Active/resolved/inactive/entered-in-error status, onset, verification, severity, stage, body site, source, clinician, and notes.
- User-reported versus clinician-diagnosed distinction.
- Multiple coding systems and original text preservation.
- Correction/amendment without destroying the source record.
- Chronic-condition-specific modules as separate, validated scope rather than generic assumptions.

## 14. Medical and clinical history
- Past illnesses, childhood history, hospitalizations, emergency visits, surgeries, procedures, injuries, transfusions, implants/devices, and significant events.
- Dates with uncertain precision, facility/provider, indication, outcome, complications, and source.
- Obstetric, gynecologic, reproductive, sexual, and gender-affirming care only with explicit privacy controls and inclusive UX.
- Dental, vision, hearing, dermatology, and other specialty histories.

## 15. Family history and genetics
- Relationship, condition, age/onset, status, cause of death where voluntarily supplied, and uncertainty.
- Pedigree-style data only when justified and protected.
- Genetic test/report storage, source, consent, implications, and strict sharing controls.
- No deterministic risk conclusions from family/genetic data without validated clinical scope.

## 16. Allergies, intolerances, and adverse reactions
- Substance, category, reaction, severity, criticality, onset, verification, status, recorder/source, and notes.
- Distinguish allergy, intolerance, side effect, contraindication, and preference.
- High-visibility emergency summary with controlled editing and provenance.
- Interaction checking only with licensed, current, validated data and explicit limitations.

## 17. Medications and supplements
- Medication/product identity, generic/brand, strength, dose, unit, form, route, frequency, timing, instructions, indication, prescriber, pharmacy, start/end, status, and source.
- PRN conditions, taper schedules, complex regimens, timezones/travel, refill/supply, and adherence events.
- Reminders, taken/skipped/delayed/unknown, reason, side effects, symptoms, and notes.
- Supplements, vitamins, traditional/complementary products, and user-entered uncertainty.
- Reconciliation across user, prescription, discharge, and imported records; never auto-merge or auto-adjust.
- Medication information and interaction features require licensed evidence, update process, and clinical/regulatory review.

## 18. Immunizations
- Vaccine/product, disease target, dose number, date, lot, manufacturer, route/site, provider/facility, certificate, source, status, and adverse event.
- Schedule recommendations by jurisdiction/age/risk only from approved current sources.
- Reminder, due/overdue logic, travel vaccines, exemptions/contraindications, and uncertain records.

## 19. Preventive care and screenings
- Screening type, eligibility factors, last result, next due, recommendation source/version, clinician override, and user choice.
- Dental, vision, hearing, cancer, cardiovascular, metabolic, infectious disease, bone, reproductive, and age/risk-based preventive care as applicable.
- No universal recommendations without jurisdiction, age, sex/anatomy, risk, and guideline context.

## 20. Labs, pathology, and diagnostic tests
- Order, specimen, collection/result times, analyte, value, unit, reference range supplied by lab, flags, method, status, lab/facility, report, and provenance.
- Panels, corrected results, preliminary/final, qualitative results, comments, and attachments.
- LOINC/other coding where supplied; preserve original names and units.
- Trend charts must not imply diagnosis and must handle changed methods/ranges/units.
- Critical-result workflows only if the product has an approved clinical role and reliable notification responsibility.

## 21. Imaging and other diagnostics
- Imaging study, modality, body site, date, facility, indication, report, impression, images/link, and provenance.
- ECG, pulmonary function, sleep study, pathology, and other diagnostic documents.
- DICOM or large-image support only with explicit storage, viewer, privacy, performance, and licensing requirements.
- AI interpretation is separate regulated/high-risk scope.

## 22. Encounters, providers, facilities, and care team
- Appointment, encounter type, date/time/timezone, reason, provider/facility, mode, notes, outcomes, and follow-up.
- Care-team roles, contact details, verification/source, and sharing permissions.
- Provider discovery, booking, telehealth, messaging, and payments as separate domains with applicable regulation.
- User-prepared visit agenda, questions, symptom summary, medication list, and export.

## 23. Care plans, tasks, and goals
- Plan author/source, condition/context, goal, intervention/activity, schedule, status, start/end, review date, and responsible person.
- Distinguish clinician-authored plan from app suggestion and user goal.
- Dependencies, contraindications, adherence, barriers, completion, and outcome.
- Changes require provenance and must not overwrite clinician instructions.

## 24. Documents and records management
- Upload/photo/scan/import, file type/size, malware scanning, OCR, classification, source, date, tags, version, and original preservation.
- Prescriptions, discharge summaries, reports, certificates, bills/insurance, referrals, and advance directives.
- OCR confidence, user correction, field-level provenance, and no silent extraction acceptance.
- Search, timeline, folders/tags, duplicate detection, sharing, watermarking, export, retention, and deletion.

## 25. Devices, wearables, and platform health stores
- Android Health Connect and Apple Health permission-by-data-type, read/write direction, historical/background access, and revocation.
- Device identity, manufacturer/model, firmware/app version, recording method, calibration, data origin, and sync cursor.
- Supported types, limitations, duplicate handling, source priority, backfill, deletion propagation, and timezone behavior.
- Connected medical devices require device/regulatory/cybersecurity assessment.

## 26. Interoperability and health-record exchange
- FHIR version/profile, SMART authorization, terminology, validation, pagination, subscriptions/bulk data when applicable, and conformance testing.
- Import/export of patient summary, observations, conditions, allergies, medications, immunizations, procedures, diagnostic reports, documents, care plans, consent, provenance, and audit.
- ABDM/ABHA optional integration: identity/linking, HIP/HIU role, consent request/grant/revoke, record discovery/linking, encrypted exchange, sandbox/production certification, and security audit.
- Preserve original payload, signatures, issuer, version, and validation errors.

## 27. Consent, sharing, and caregiver access
- Granular selection by record/category, recipient, purpose, duration, frequency, and access mode.
- Preview, confirmation, receipt, status, expiry, revocation, denial, emergency/break-glass policy, and audit.
- Share links with expiration, authentication, download controls, watermarking, and recipient verification.
- Caregiver/dependent permissions by capability and data category; age/guardianship transitions.
- Research consent separate from care/product consent, with withdrawal and governance.

## 28. Privacy rights and data lifecycle
- Privacy notice, just-in-time disclosures, consent history, processor list, data-use controls, and policy version acceptance.
- Access, correction/amendment, export/portability, deletion, restriction/withdrawal, account closure, grievance, and appeal/support.
- Retention schedule by data type and jurisdiction; backup deletion/expiry; legal holds where applicable.
- Data residency, cross-border transfer, subprocessors, breach response, and user notification.
- No sale/advertising use of health data; no sensitive content in telemetry or marketing systems.

## 29. Insights, trends, and correlations
- Time-series summaries, baselines, trends, goals, adherence, and user-defined comparisons.
- Data completeness, source mix, confidence, missing data, changed devices/methods, and timezone handling.
- Correlation language must not imply causation.
- Formula/model/version, inputs, exclusions, and explainability.
- Export underlying data and allow user to hide or disable insights.

## 30. Recommendations, coaching, and education
- General educational content, low-risk wellness suggestions, behavior-change techniques, and personalized plans within approved scope.
- Evidence source/version, intended population, contraindications, review date, cultural adaptation, and plain-language summary.
- User choice, dismiss/snooze, why shown, and feedback without coercion.
- Clear distinction between education, app suggestion, clinician advice, and regulated clinical recommendation.

## 31. Alerts, reminders, and notifications
- Medication, appointment, measurement, activity, hydration, sleep, preventive care, care-plan, consent expiry, and device-sync reminders.
- Priority, channel, quiet hours, timezone/travel, escalation, deduplication, acknowledgement, snooze, and expiry.
- Sensitive content minimized on lock screen/email/SMS.
- Health alerts require source data, freshness, rule version, explanation, false-positive/negative analysis, and safe fallback.

## 32. AI assistant and automation
- Approved use cases, prohibited use cases, model/provider, data boundary, user consent, retention, training-use settings, and region.
- Retrieval sources, citations, freshness, prompt/model versioning, structured output, tool permissions, and prompt-injection defense.
- Evaluation for factuality, medical hallucination, bias, privacy leakage, unsafe reassurance, dosing/diagnosis refusal, and crisis handling.
- Non-AI fallback, feature flags, kill switch, incident monitoring, and user correction/feedback.

## 33. Emergency, crisis, and safety
- Emergency profile, allergies, medications, conditions, contacts, clinician details, and last updated date.
- Country-specific emergency/crisis resources managed as reviewed configuration.
- Clear limitations: app not continuously monitored; data may be incomplete/stale; no guarantee of emergency response.
- No generative-only triage. Deterministic flows must fail safely and remain available offline where feasible.

## 34. Accessibility, inclusion, and health literacy
- WCAG 2.2 AA, native accessibility, dynamic text, screen readers, keyboard/switch, contrast, target size, reduced motion, captions, and accessible charts.
- Plain language, multilingual content, reading level, glossary, progressive disclosure, and teach-back/confirmation for critical actions.
- Disability-inclusive activity/nutrition goals and non-stigmatizing language for weight, mental health, disability, substance use, and adherence.
- Shared-device privacy, low bandwidth, low-end devices, and offline-first critical workflows.

## 35. Localization and regionalization
- Language, locale, calendar, date/time, timezone, daylight saving, number format, units, names/addresses, and right-to-left support.
- Regional food databases, serving conventions, cultural diets, exercise norms, and content review.
- Jurisdiction-specific emergency resources, guidelines, consent text, privacy rights, retention, and medical disclaimers.

## 36. Security
- Authentication, passkeys/MFA, recovery, session/device management, step-up authentication, and suspicious-login response.
- Object-level authorization, caregiver/dependent boundaries, admin/support access, break-glass, and privileged-action audit.
- Encryption, key management/rotation, secure local storage, network security, certificate handling, export protection, and secure deletion.
- ASVS/MASVS verification, threat modeling, SAST/SCA/DAST, SBOM, secret scanning, code signing, dependency/update policy, and penetration testing.
- Incident response, breach assessment/notification, backups, restore drills, disaster recovery, business continuity, and vulnerability disclosure.

## 37. Data quality and provenance
- Source, acquisition method, device, author, timestamp/offset, original/normalized value, unit, code, version, confidence, and transformation history.
- Duplicate detection, reconciliation, conflict presentation, correction, entered-in-error, and audit.
- Validation levels: syntactic, semantic, plausibility, source authenticity, and user confirmation.
- Data-quality score must be transparent and must not masquerade as clinical validity.

## 38. Offline, sync, and resilience
- Offline read/write scope, encrypted cache, queue, retry, idempotency, conflict resolution, sync status, and user recovery.
- Time/clock skew, timezone travel, duplicate imports, partial batches, revoked permission, account switch, and deletion propagation.
- Dependency outage, degraded mode, maintenance, force upgrade, schema migration, and backward compatibility.
- Critical information availability and backup/restore objectives.

## 39. Performance and scalability
- Startup, navigation, search, timeline, chart, import, sync, export, and API latency budgets.
- Battery, network, storage, background processing, and large-record/document behavior.
- Rate limits, quotas, pagination, caching without privacy leakage, and graceful degradation.
- Capacity assumptions and load tests tied to expected users/data volume.

## 40. Observability, support, and operations
- Metrics, logs, traces, audits, dashboards, alerts, SLOs, error budgets, and runbooks.
- Strict telemetry allow lists; no health values, free text, tokens, or sensitive identifiers.
- Support diagnostics with user consent, redaction, access expiry, and audit.
- Release, migration, rollback/forward-fix, feature flags, kill switches, incident communications, and status page.

## 41. Testing and validation
- Unit, property-based, mutation, integration, contract, UI, accessibility, security, performance, reliability, offline/sync, migration, and disaster-recovery tests.
- Clinical-rule validation with independent test vectors, clinician approval, false-positive/negative analysis, and versioned evidence.
- Device/OS compatibility and real assistive-technology testing.
- Synthetic/de-identified data only; test-data governance and reproducibility.
- Traceability from requirement and risk to code, test, result, review, and release.

## 42. Compliance and market readiness
- Applicability assessment for India DPDP/ABDM, GDPR, HIPAA/BAA, FTC health-breach obligations, consumer protection, accessibility, app-store policies, and medical-device regulation.
- Privacy/security documentation, processor agreements, consent evidence, records of processing, DPIA/risk assessment where applicable, and incident/breach procedures.
- Apple Health and Android Health Connect declarations, purpose strings, permission minimization, and store-review evidence.
- Marketing/claims review so the product does not exceed validated intended use.
- No compliance claim without accountable approval and evidence.

## 43. Commercial, research, and ecosystem considerations
- Subscription, family plan, provider-sponsored access, reimbursement, insurance, employer, and research models evaluated for privacy conflicts.
- Data portability and exit; no hostage design.
- Research governance, ethics review, consent, de-identification, dataset access, publication, and withdrawal.
- Third-party SDK inventory and prohibition of advertising trackers in health-data flows.
- Vendor exit, processor failure, model-provider change, and data-return/deletion obligations.
