package com.abhishekns.personalhealth.core.foundation

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class LocalDiagnosticsTest {
    @Test
    fun readyPreviewContainsOnlyAllowListedCoarseMetadata() = runTest {
        val provider = provider(
            ApplicationStartupState.Ready(
                StorageInitialization.EXISTING,
                SecurityCapabilityClass.TRUSTED_HARDWARE,
            ),
            count = { 27 },
        )

        val preview = provider.preview()

        assertEquals(DiagnosticVersion.parse("0.1.0"), preview.appVersion)
        assertEquals(4, preview.schemaVersion)
        assertEquals(1, preview.backupContainerVersion)
        assertEquals(35, preview.deviceApiLevel)
        assertEquals(DiagnosticHealthState.READY, preview.healthState)
        assertEquals(DiagnosticReasonCode.NONE, preview.reasonCode)
        assertEquals(SecurityCapabilityClass.TRUSTED_HARDWARE, preview.securityCapability)
        assertEquals(27, preview.aggregateRecordCount)
        assertNull(preview.storageReasonCode)
        assertEquals(
            setOf(
                "appVersion",
                "schemaVersion",
                "backupContainerVersion",
                "deviceApiLevel",
                "healthState",
                "reasonCode",
                "storageReasonCode",
                "securityCapability",
                "aggregateRecordCount",
            ),
            LocalDiagnosticSnapshot::class.java.declaredFields
                .filterNot { it.isSynthetic }
                .mapTo(linkedSetOf()) { it.name },
        )
    }

    @Test
    fun recoveryPreviewHasNoCountsOrFailureDetails() = runTest {
        val seededSecret = "record-id value filename.phbackup /private/path"
        val provider = provider(
            ApplicationStartupState.RecoveryRequired(
                reason = StartupRecoveryReason.ENCRYPTED_STORAGE_UNAVAILABLE,
                storageReason = StorageRecoveryCode.KEY_ENVELOPE_AUTHENTICATION_FAILED,
                availableActions = setOf(
                    RecoveryAction.RETRY,
                    RecoveryAction.COMPLETE_RESET,
                ),
            ),
            count = { error(seededSecret) },
        )

        val preview = provider.preview()

        assertEquals(DiagnosticHealthState.RECOVERY_REQUIRED, preview.healthState)
        assertEquals(
            DiagnosticReasonCode.ENCRYPTED_STORAGE_UNAVAILABLE,
            preview.reasonCode,
        )
        assertNull(preview.aggregateRecordCount)
        assertFalse(preview.toString().contains(seededSecret))
    }

    @Test
    fun versionRejectsFreeTextPathsAndIdentifiers() {
        listOf(
            "1.0 debug",
            "/data/user/0",
            "record-id",
            "1.0\nsecret",
        ).forEach { unsafe ->
            assertFailsWith<IllegalArgumentException> {
                DiagnosticVersion.parse(unsafe)
            }
        }
    }

    @Test
    fun invalidStateReasonCombinationsAreRejected() {
        assertFailsWith<IllegalArgumentException> {
            LocalDiagnosticSnapshot(
                appVersion = DiagnosticVersion.parse("1"),
                schemaVersion = 4,
                backupContainerVersion = 1,
                deviceApiLevel = 35,
                healthState = DiagnosticHealthState.READY,
                reasonCode = DiagnosticReasonCode.UNEXPECTED_STARTUP_FAILURE,
                storageReasonCode = null,
                securityCapability = SecurityCapabilityClass.UNKNOWN,
                aggregateRecordCount = 0,
            )
        }
    }

    private fun provider(
        state: ApplicationStartupState,
        count: () -> Long,
    ) = LocalDiagnosticsProvider(
        appVersion = DiagnosticVersion.parse("0.1.0"),
        schemaVersion = 4,
        backupContainerVersion = 1,
        deviceApiLevel = 35,
        startupState = { state },
        recordCounter = AggregateRecordCounter { count() },
    )
}
