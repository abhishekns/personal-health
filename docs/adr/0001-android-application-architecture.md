# ADR-0001: Modular local-first Android architecture

- Status: proposed
- Date: 2026-08-06
- Decision owners: Engineering, product, security, privacy, and accessibility owners
- Related requirements/risks: `PH-FOUND-*`; offline operation, framework coupling,
  sensitive-data leakage, and inaccessible critical flows

## Context
The MVP is a single-adult Android wellness tracker with no required account or
backend. It must support manual offline use, later read selected Health Connect
data, and keep wellness domain rules independent of Android frameworks.

## Decision drivers
- Android 9 / API 28 minimum.
- Kotlin and Jetpack Compose baseline.
- Local-first operation and one source of truth.
- Testability of safety and privacy behavior without a device.
- Small vertical feature slices with stable requirement traceability.
- Accessibility and localization in every flow.

## Options considered

### Single app module
Fast initial setup but permits UI, Room, Health Connect, and domain policies to
couple. It weakens boundaries and increases regression risk as domains are added.

### Layered packages in one module
Provides conventions with low Gradle overhead, but package boundaries are easy to
violate and sensitive adapters remain transitively visible.

### Modular layered architecture
Uses Compose UI, ViewModels with immutable state, domain use cases, repository
interfaces, and platform adapters in separate Gradle modules. It adds build
configuration but enforces direction and supports focused tests.

## Decision
Adopt the modular layered architecture defined in
[`../architecture/android-wellness-architecture.md`](../architecture/android-wellness-architecture.md).
Use unidirectional data flow, repositories as the data boundary, Kotlin coroutines
and `Flow`, and constructor-injected interfaces. Domain modules contain no Android
types.

Start only with modules needed for the foundation. Add a feature module when its
requirements are approved; do not create empty speculative modules.

## Consequences
- Domain validation, correction, conflicts, and time handling are fast JVM tests.
- Room, SQLCipher, Keystore, document providers, and Health Connect remain
  replaceable adapters.
- More Gradle modules and mapping code must be maintained.
- Cross-module changes require deliberate API evolution.
- Accessibility state can be tested independently from rendering, but real
  assistive-technology testing remains required.

## Verification
- Dependency graph has no edge from core domain/data APIs to Android or feature UI.
- Architecture tests reject prohibited package/module dependencies.
- ViewModels never receive DAOs, `ContentResolver`, Keystore, or Health Connect
  clients.
- Each requirement maps to a use case, adapter test, or UI state test.

## Review/expiry
Review after two domain slices or if build time, API duplication, or feature
coupling exceeds agreed budgets.

