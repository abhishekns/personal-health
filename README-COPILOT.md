# Using the Personal Health Copilot Kit

## Install
Copy the contents of this kit into the root of the application repository. Preserve the `.github` directory.

## Recommended sequence
1. Run `01-product-discovery.prompt.md` to create the product scope and classify the intended use.
2. Review every row in `docs/requirements-coverage-matrix.md`; mark it MVP, later, not applicable, or prohibited.
3. Run `02-generate-requirements.prompt.md` one bounded capability at a time.
4. Run `03-design-architecture.prompt.md` after requirements are approved.
5. Use `04-implement-feature.prompt.md` for small, traceable vertical slices.
6. Use `05-review-feature.prompt.md` before merge.
7. Run `06-threat-model.prompt.md` for new trust boundaries, sensitive integrations, sharing, AI, or clinically meaningful behavior.

## Important operating rule
Do not ask Copilot to “build the whole health app.” Use approved requirement IDs and bounded vertical slices. Broad implementation prompts encourage missing privacy, safety, accessibility, failure, and data-lifecycle behavior.

## Suggested initial releases
- Foundation: identity, profile, consent, privacy rights, audit/provenance, design system, secure storage, and offline/sync skeleton.
- Personal record: timeline, documents, conditions, allergies, medications, immunizations, encounters, labs, and export.
- Wellness: nutrition/hydration, activity, sleep, lifestyle, measurements, goals, and low-risk educational insights.
- Integrations: Health Connect, Apple Health, FHIR/SMART, then optional ABDM/ABHA.
- Advanced: reviewed rules, chronic-condition modules, clinician collaboration, and carefully governed AI.

Each release must remain useful without requiring all later modules.
