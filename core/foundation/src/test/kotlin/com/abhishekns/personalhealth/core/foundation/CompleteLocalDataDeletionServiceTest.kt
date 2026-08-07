package com.abhishekns.personalhealth.core.foundation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CompleteLocalDataDeletionServiceTest {
    @Test
    fun deletesEveryOwnedArtifactAfterClosingDatabaseAndRemovesKeyLast() = runTest {
        val events = mutableListOf<String>()
        val stateStore = FakeStateStore(events = events)
        val cleaners = completeCleaners(events = events)
        val service = service(stateStore, cleaners) {
            events += "close"
            ArtifactOperationResult.Removed
        }

        val result = assertIs<CompleteDeletionResult.Completed>(service.delete())

        assertEquals(1, result.attempt)
        assertEquals(DeletionOperationState.Completed(1), stateStore.state)
        assertEquals("state:Pending", events.first())
        assertTrue(events.indexOf("close") < events.indexOf("remove:DATABASE"))
        assertTrue(
            events.indexOf("remove:WRAPPED_DATABASE_KEY") <
                events.indexOf("remove:KEYSTORE_WRAPPING_KEY"),
        )
        assertEquals(
            SensitiveArtifactKind.entries.toSet(),
            cleaners.filterNot(FakeCleaner::present).mapTo(linkedSetOf()) { it.kind },
        )
    }

    @Test
    fun falseRemovalNeverBecomesSuccessEvenWhenArtifactAppearsAbsent() = runTest {
        val failing = FakeCleaner(
            SensitiveArtifactKind.SENSITIVE_CACHE,
            removeResult = ArtifactOperationResult.NotRemoved,
            present = false,
        )
        val service = service(
            cleaners = completeCleaners(replacement = failing),
        )

        val result = assertIs<CompleteDeletionResult.Incomplete>(service.delete())

        assertEquals(DeletionFailureStage.ARTIFACT_REMOVAL, result.primaryFailure.stage)
        assertEquals(SensitiveArtifactKind.SENSITIVE_CACHE, result.primaryFailure.artifact)
        assertTrue(result.residualArtifacts.isEmpty())
    }

    @Test
    fun thrownPrimaryFailureAndPresentResidualAreRetainedWithoutArtifactDetails() = runTest {
        val primary = IllegalStateException("private/path/that/must/not/be-rendered")
        val failing = FakeCleaner(
            SensitiveArtifactKind.RESTORE_STAGING,
            removeFailure = primary,
        )
        val service = service(
            cleaners = completeCleaners(replacement = failing),
        )

        val result = assertIs<CompleteDeletionResult.Incomplete>(service.delete())

        assertSame(primary, result.primaryFailure.cause)
        assertEquals(
            setOf(
                ResidualArtifact(
                    SensitiveArtifactKind.RESTORE_STAGING,
                    ResidualCertainty.PRESENT,
                ),
            ),
            result.residualArtifacts,
        )
        assertTrue(primary.message.orEmpty() !in result.primaryFailure.toString())
    }

    @Test
    fun unknownResidualIsActionableWhenVerificationThrows() = runTest {
        val failing = FakeCleaner(
            SensitiveArtifactKind.SENSITIVE_FILES,
            presenceFailure = IllegalStateException("inspection failed"),
        )

        val result = assertIs<CompleteDeletionResult.Incomplete>(
            service(cleaners = completeCleaners(replacement = failing)).delete(),
        )

        assertEquals(
            ResidualArtifact(
                SensitiveArtifactKind.SENSITIVE_FILES,
                ResidualCertainty.UNKNOWN,
            ),
            result.residualArtifacts.single(),
        )
        assertEquals(
            DeletionFailureStage.RESIDUAL_VERIFICATION,
            result.primaryFailure.stage,
        )
    }

    @Test
    fun closeFailureStopsAllDeletionAndPreservesArtifacts() = runTest {
        val cleaners = completeCleaners()

        val result = assertIs<CompleteDeletionResult.Incomplete>(
            service(cleaners = cleaners) { ArtifactOperationResult.NotRemoved }.delete(),
        )

        assertEquals(DeletionFailureStage.DATABASE_CLOSE, result.primaryFailure.stage)
        assertTrue(cleaners.all(FakeCleaner::present))
        assertEquals(SensitiveArtifactKind.entries.size, result.residualArtifacts.size)
    }

    @Test
    fun repeatedDeletionIsIdempotentAndAdvancesDurableAttempt() = runTest {
        val stateStore = FakeStateStore()
        val service = service(stateStore = stateStore)

        assertEquals(1, assertIs<CompleteDeletionResult.Completed>(service.delete()).attempt)
        assertEquals(2, assertIs<CompleteDeletionResult.Completed>(service.delete()).attempt)
        assertEquals(DeletionOperationState.Completed(2), stateStore.state)
    }

    @Test
    fun cancellationRemainsPendingAndStartupRetryCompletes() = runTest {
        val stateStore = FakeStateStore()
        val interrupted = FakeCleaner(
            SensitiveArtifactKind.BACKUP_STAGING,
            removeFailure = CancellationException("process interrupted"),
        )
        val service = service(
            stateStore = stateStore,
            cleaners = completeCleaners(replacement = interrupted),
        )

        assertFailsWith<CancellationException> { service.delete() }
        assertEquals(DeletionOperationState.Pending(1), stateStore.state)

        interrupted.removeFailure = null
        assertIs<CompleteDeletionResult.Completed>(service.retryIfRequired())
        assertEquals(DeletionOperationState.Completed(2), stateStore.state)
        assertNull(service.retryIfRequired())
    }

    @Test
    fun corruptControlStateTriggersAFullConservativeRetry() = runTest {
        val stateStore = FakeStateStore(
            DeletionOperationState.Failed(
                attempt = 0,
                reason = DeletionStateFailureReason.CONTROL_STATE_CORRUPT,
            ),
        )
        val service = service(stateStore = stateStore)

        val result = assertIs<CompleteDeletionResult.Completed>(
            service.retryIfRequired(),
        )

        assertEquals(1, result.attempt)
        assertEquals(DeletionOperationState.Completed(1), stateStore.state)
    }

    @Test
    fun concurrentAttemptIsRejectedWithoutChangingCurrentAttempt() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val blocking = FakeCleaner(
            SensitiveArtifactKind.DATABASE,
            beforeRemove = {
                entered.complete(Unit)
                release.await()
            },
        )
        val service = service(cleaners = completeCleaners(replacement = blocking))
        val first = async { service.delete() }
        entered.await()

        assertEquals(CompleteDeletionResult.AlreadyInProgress, service.delete())

        release.complete(Unit)
        assertIs<CompleteDeletionResult.Completed>(first.await())
    }

    @Test
    fun failureStateWriteDoesNotReplacePrimaryCleanupFailure() = runTest {
        val cleanupFailure = IllegalStateException("cleanup")
        val stateFailure = IllegalStateException("state")
        val stateStore = FakeStateStore(failFailedWrite = stateFailure)
        val failing = FakeCleaner(
            SensitiveArtifactKind.DATABASE_JOURNALS,
            removeFailure = cleanupFailure,
        )

        val result = assertIs<CompleteDeletionResult.Incomplete>(
            service(
                stateStore,
                completeCleaners(replacement = failing),
            ).delete(),
        )

        assertSame(cleanupFailure, result.primaryFailure.cause)
        assertSame(stateFailure, result.statePersistenceFailure?.cause)
    }

    private fun service(
        stateStore: FakeStateStore = FakeStateStore(),
        cleaners: List<FakeCleaner> = completeCleaners(),
        close: suspend () -> ArtifactOperationResult = {
            ArtifactOperationResult.Removed
        },
    ) = CompleteLocalDataDeletionService(
        stateStore = stateStore,
        databaseAccessStopper = DatabaseAccessStopper { close() },
        cleaners = cleaners,
    )

    private fun completeCleaners(
        events: MutableList<String> = mutableListOf(),
        replacement: FakeCleaner? = null,
    ): List<FakeCleaner> = SensitiveArtifactKind.entries.map { kind ->
        if (replacement?.kind == kind) replacement else FakeCleaner(kind, events = events)
    }

    private class FakeStateStore(
        var state: DeletionOperationState = DeletionOperationState.NotStarted,
        private val events: MutableList<String> = mutableListOf(),
        private val failFailedWrite: Exception? = null,
    ) : DeletionStateStore {
        override suspend fun read(): DeletionOperationState = state

        override suspend fun write(state: DeletionOperationState) {
            if (state is DeletionOperationState.Failed && failFailedWrite != null) {
                throw failFailedWrite
            }
            events += "state:${state::class.simpleName}"
            this.state = state
        }
    }

    private class FakeCleaner(
        override val kind: SensitiveArtifactKind,
        private val removeResult: ArtifactOperationResult =
            ArtifactOperationResult.Removed,
        var removeFailure: Exception? = null,
        var present: Boolean = true,
        private val presenceFailure: Exception? = null,
        private val events: MutableList<String> = mutableListOf(),
        private val beforeRemove: suspend () -> Unit = {},
    ) : SensitiveArtifactCleaner {
        override suspend fun remove(): ArtifactOperationResult {
            events += "remove:$kind"
            beforeRemove()
            removeFailure?.let { throw it }
            if (removeResult == ArtifactOperationResult.Removed) present = false
            return removeResult
        }

        override suspend fun isPresent(): Boolean {
            presenceFailure?.let { throw it }
            return present
        }
    }
}
