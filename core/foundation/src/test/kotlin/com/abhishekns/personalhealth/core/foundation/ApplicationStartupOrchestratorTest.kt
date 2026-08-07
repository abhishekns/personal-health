package com.abhishekns.personalhealth.core.foundation

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ApplicationStartupOrchestratorTest {
    @Test
    fun startupMovesFromLoadingToReadyAfterRecoveryChecks() = runTest {
        val fixture = fixture()

        fixture.orchestrator.start()

        assertEquals(
            ApplicationStartupState.Ready(
                StorageInitialization.EXISTING,
                SecurityCapabilityClass.STRONGBOX,
            ),
            fixture.orchestrator.state.value,
        )
        assertEquals(listOf("staging", "open"), fixture.events)
    }

    @Test
    fun pendingDeletionRetriesBeforeStagingAndStorageOpen() = runTest {
        val fixture = fixture(
            deletionState = DeletionOperationState.Pending(4),
        )

        fixture.orchestrator.start()

        assertIs<ApplicationStartupState.Ready>(fixture.orchestrator.state.value)
        assertEquals("close", fixture.events.first())
        assertEquals(DeletionOperationState.Completed(5), fixture.stateStore.state)
    }

    @Test
    fun incompleteDeletionRemainsActionableAndDoesNotOpenStorage() = runTest {
        val fixture = fixture(
            deletionState = DeletionOperationState.Failed(1),
            residual = SensitiveArtifactKind.DATABASE,
        )

        fixture.orchestrator.start()

        val state = assertIs<ApplicationStartupState.RecoveryRequired>(
            fixture.orchestrator.state.value,
        )
        assertEquals(
            StartupRecoveryReason.COMPLETE_DELETION_INCOMPLETE,
            state.reason,
        )
        assertTrue(RecoveryAction.RETRY in state.availableActions)
        assertTrue(RecoveryAction.COMPLETE_RESET in state.availableActions)
        assertTrue("open" !in fixture.events)
    }

    @Test
    fun restoreCleanupFailureBlocksDatabaseOpen() = runTest {
        val fixture = fixture(stagingResult = StagingRecoveryResult.CleanupFailed)

        fixture.orchestrator.start()

        val state = assertIs<ApplicationStartupState.RecoveryRequired>(
            fixture.orchestrator.state.value,
        )
        assertEquals(StartupRecoveryReason.RESTORE_STAGING_CLEANUP_FAILED, state.reason)
        assertTrue("open" !in fixture.events)
    }

    @Test
    fun unreadableEncryptedStorageIsNeverRecreatedOrReportedReady() = runTest {
        val fixture = fixture(
            openResult = StorageOpenResult.RecoveryRequired(
                StorageRecoveryCode.DATABASE_UNREADABLE,
            ),
        )

        fixture.orchestrator.start()

        val state = assertIs<ApplicationStartupState.RecoveryRequired>(
            fixture.orchestrator.state.value,
        )
        assertEquals(StorageRecoveryCode.DATABASE_UNREADABLE, state.storageReason)
        assertEquals(listOf("staging", "open"), fixture.events)
    }

    @Test
    fun retryReevaluatesRecoveryAndCanBecomeReady() = runTest {
        var result: StorageOpenResult = StorageOpenResult.RecoveryRequired(
            StorageRecoveryCode.KEYSTORE_UNAVAILABLE,
        )
        val fixture = fixture(open = { result })
        fixture.orchestrator.start()
        result = StorageOpenResult.Ready(
            StorageInitialization.EXISTING,
            SecurityCapabilityClass.SOFTWARE,
        )

        fixture.orchestrator.retry()

        assertIs<ApplicationStartupState.Ready>(fixture.orchestrator.state.value)
        assertEquals(2, fixture.events.count { it == "open" })
    }

    @Test
    fun completeResetDeletesThenCreatesOnlyAFirstUseStore() = runTest {
        val fixture = fixture(
            openResult = StorageOpenResult.Ready(
                StorageInitialization.FIRST_USE,
                SecurityCapabilityClass.HARDWARE_BACKED,
            ),
        )

        fixture.orchestrator.completeReset(DestructiveActionDecision.CONFIRM)

        val ready = assertIs<ApplicationStartupState.Ready>(
            fixture.orchestrator.state.value,
        )
        assertEquals(StorageInitialization.FIRST_USE, ready.initialization)
        assertTrue(fixture.events.indexOf("close") < fixture.events.indexOf("open"))
    }

    @Test
    fun cancelledResetPreservesReadyStateAndDoesNotTouchStorage() = runTest {
        val fixture = fixture()
        fixture.orchestrator.start()
        fixture.events.clear()
        val priorState = fixture.orchestrator.state.value

        val result = fixture.orchestrator.completeReset(
            DestructiveActionDecision.CANCEL,
        )

        assertEquals(CompleteResetActionResult.Cancelled, result)
        assertEquals(priorState, fixture.orchestrator.state.value)
        assertTrue(fixture.events.isEmpty())
    }

    private fun fixture(
        deletionState: DeletionOperationState = DeletionOperationState.NotStarted,
        residual: SensitiveArtifactKind? = null,
        stagingResult: StagingRecoveryResult = StagingRecoveryResult.Clean,
        openResult: StorageOpenResult = StorageOpenResult.Ready(
            StorageInitialization.EXISTING,
            SecurityCapabilityClass.STRONGBOX,
        ),
        open: (() -> StorageOpenResult)? = null,
    ): Fixture {
        val events = mutableListOf<String>()
        val stateStore = MemoryStateStore(deletionState)
        val cleaners = SensitiveArtifactKind.entries.map { kind ->
            object : SensitiveArtifactCleaner {
                override val kind = kind
                var present = kind == residual

                override suspend fun remove(): ArtifactOperationResult {
                    events += "remove:$kind"
                    if (kind != residual) present = false
                    return if (present) {
                        ArtifactOperationResult.NotRemoved
                    } else {
                        ArtifactOperationResult.Removed
                    }
                }

                override suspend fun isPresent(): Boolean = present
            }
        }
        val deletion = CompleteLocalDataDeletionService(
            stateStore,
            DatabaseAccessStopper {
                events += "close"
                ArtifactOperationResult.Removed
            },
            cleaners,
        )
        val orchestrator = ApplicationStartupOrchestrator(
            deletion,
            RestoreStagingRecovery {
                events += "staging"
                stagingResult
            },
            EncryptedStorageGateway {
                events += "open"
                open?.invoke() ?: openResult
            },
        )
        return Fixture(orchestrator, stateStore, events)
    }

    private data class Fixture(
        val orchestrator: ApplicationStartupOrchestrator,
        val stateStore: MemoryStateStore,
        val events: MutableList<String>,
    )

    private class MemoryStateStore(
        var state: DeletionOperationState,
    ) : DeletionStateStore {
        override suspend fun read() = state

        override suspend fun write(state: DeletionOperationState) {
            this.state = state
        }
    }
}
