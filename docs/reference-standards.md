# Reference Standards and Policy Baseline

Copilot must verify current versions and applicability before implementation. This list is a design baseline, not a legal-compliance certificate.

## Copilot repository configuration
- GitHub repository-wide custom instructions: `.github/copilot-instructions.md`.
- Path-specific custom instructions: `.github/instructions/*.instructions.md` with `applyTo` frontmatter.
- Reusable IDE prompt files: `.github/prompts/*.prompt.md`.
- Agent instructions may additionally use `AGENTS.md` where appropriate.

## Health interoperability and terminology
- HL7 FHIR; select the version/profile required by the target ecosystem and document it.
- SMART App Launch for standards-based authorization to FHIR systems.
- ABDM/ABHA sandbox and production specifications for India integrations.
- Android Health Connect and Apple Health/HealthKit platform requirements.
- UCUM for units where supported.
- LOINC for laboratory/observation concepts where licensed/appropriate.
- SNOMED CT for clinical terminology where licensed/appropriate.
- RxNorm for US medication normalization where applicable; use jurisdiction-appropriate medication dictionaries elsewhere.
- ICD classifications only for their intended classification/reporting use.

## Privacy and regulation
- India Digital Personal Data Protection Act and Rules; ABDM Health Data Management Policy and integration requirements when applicable.
- EU/EEA GDPR, including special-category health data and DPIA/rights obligations where applicable.
- US HIPAA only when the organization is a covered entity/business associate or otherwise in scope; assess business relationships.
- US FTC Health Breach Notification Rule and consumer-protection obligations for non-HIPAA health apps where applicable.
- FDA and relevant national medical-device/software rules when functionality crosses from general wellness/record-keeping into regulated claims or high-risk decision support.
- Apple App Store and Google Play health-data policies.

## Security and quality
- OWASP ASVS for backend/web application controls.
- OWASP MASVS and MASTG for mobile security and testing.
- NIST Secure Software Development Framework.
- Threat modeling, SBOM, SAST, SCA, DAST, secrets scanning, infrastructure-as-code scanning, signed builds, vulnerability management, and incident response.

## Accessibility and design
- WCAG 2.2 AA for web-equivalent content and interactions.
- Apple and Android platform accessibility and health-data UX guidance.
- Plain-language, health-literacy, inclusive-design, and non-stigmatizing content review.

## Clinical safety and evidence
- A named clinical-safety owner and documented hazard/risk process for any feature that interprets health data or influences decisions.
- Versioned evidence sources, intended population, contraindications, review dates, independent validation, and change control.
- Regulated-quality systems and standards must be selected by qualified regulatory/quality professionals when the intended use requires them.
