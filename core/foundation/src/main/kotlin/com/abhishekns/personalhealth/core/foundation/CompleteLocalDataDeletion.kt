package com.abhishekns.personalhealth.core.foundation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex

enum class SensitiveArtifactKind {
    DATABASE,
    DATABASE_JOURNALS,
    BACKUP_STAGING,
    RESTORE_STAGING,
    SENSITIVE_PREFERENCES,
    SENSITIVE_FILES,
    SENSITIVE_CACHE,
    WRAPPED_DATABASE_KEY,
    KEYSTORE_WRAPPING_KEY,
}

enum class ResidualCertainty {
    PRESENT,
    UNKNOWN,
}

data class ResidualArtifact(
    val kind: SensitiveArtifactKind,
    val certainty: ResidualCertainty,
)

sealed interface ArtifactOperationResult {
    data object Removed : ArtifactOperationResult

    data object NotRemoved : ArtifactOperationResult
}

fun interface DatabaseAccessStopper {
    suspend fun stopAccess(): ArtifactOperationResult
}

interface SensitiveArtifactCleaner {
    val kind: SensitiveArtifactKind

    suspend fun remove(): ArtifactOperationResult

    suspend fun isPresent(): Boolean
}

sealed interface DeletionOperationState {
    data object NotStarted : DeletionOperationState

    data class Pending(val attempt: Long) : DeletionOperationState

    data class Completed(val attempt: Long) : DeletionOperationState

    data class Failed(
        val attempt: Long,
        val reason: DeletionStateFailureReason = DeletionStateFailureReason.OPERATION_FAILED,
    ) : DeletionOperationState
}

enum class DeletionStateFailureReason {
    OPERATION_FAILED,
    CONTROL_STATE_CORRUPT,
}

interface DeletionStateStore {
    suspend fun read(): DeletionOperationState

    suspend fun write(state: DeletionOperationState)
}

enum class DeletionFailureStage {
    STATE_READ,
    STATE_PENDING,
    DATABASE_CLOSE,
    ARTIFACT_REMOVAL,
    RESIDUAL_VERIFICATION,
    STATE_COMPLETION,
    STATE_FAILURE,
}

enum class DeletionFailureCode {
    REJECTED,
    EXCEPTION,
}

class DeletionFailure private constructor(
    val stage: DeletionFailureStage,
    val code: DeletionFailureCode,
    val artifact: SensitiveArtifactKind?,
    internal val cause: Throwable?,
) {
    override fun toString(): String =
        "DeletionFailure(stage=$stage, code=$code, artifact=$artifact)"

    companion object {
        fun rejected(
            stage: DeletionFailureStage,
            artifact: SensitiveArtifactKind? = null,
        ) = DeletionFailure(stage, DeletionFailureCode.REJECTED, artifact, null)

        fun exception(
            stage: DeletionFailureStage,
            cause: Throwable,
            artifact: SensitiveArtifactKind? = null,
        ) = DeletionFailure(stage, DeletionFailureCode.EXCEPTION, artifact, cause)
    }
}

sealed interface CompleteDeletionResult {
    data class Completed(val attempt: Long) : CompleteDeletionResult

    data class Incomplete(
        val attempt: Long,
        val residualArtifacts: Set<ResidualArtifact>,
        val primaryFailure: DeletionFailure,
        val statePersistenceFailure: DeletionFailure? = null,
    ) : CompleteDeletionResult

    data object AlreadyInProgress : CompleteDeletionResult
}

enum class DestructiveActionDecision {
    CANCEL,
    CONFIRM,
}

class CompleteLocalDataDeletionService(
    private val stateStore: DeletionStateStore,
    private val databaseAccessStopper: DatabaseAccessStopper,
    cleaners: Collection<SensitiveArtifactCleaner>,
) {
    private val operationLock = Mutex()
    private val cleaners = cleaners.toList()

    init {
        require(this.cleaners.map { it.kind }.toSet() == SensitiveArtifactKind.entries.toSet()) {
            "Every app-owned sensitive artifact class must have exactly one cleaner"
        }
        require(this.cleaners.size == SensitiveArtifactKind.entries.size) {
            "Sensitive artifact cleaners must not be duplicated"
        }
        require(this.cleaners.last().kind == SensitiveArtifactKind.KEYSTORE_WRAPPING_KEY) {
            "The Keystore wrapping key must be removed last"
        }
    }

    suspend fun delete(): CompleteDeletionResult {
        if (!operationLock.tryLock()) return CompleteDeletionResult.AlreadyInProgress
        try {
            return execute(previous = null)
        } finally {
            operationLock.unlock()
        }
    }

    suspend fun retryIfRequired(): CompleteDeletionResult? {
        if (!operationLock.tryLock()) return CompleteDeletionResult.AlreadyInProgress
        try {
            val state = stateStore.read()
            return when (state) {
                is DeletionOperationState.Pending,
                is DeletionOperationState.Failed,
                -> execute(state)
                DeletionOperationState.NotStarted,
                is DeletionOperationState.Completed,
                -> null
            }
        } finally {
            operationLock.unlock()
        }
    }

    suspend fun currentState(): DeletionOperationState = stateStore.read()

    private suspend fun execute(
        previous: DeletionOperationState?,
    ): CompleteDeletionResult {
        val priorState = previous ?: try {
            stateStore.read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return CompleteDeletionResult.Incomplete(
                attempt = 0,
                residualArtifacts = allUnknown(),
                primaryFailure = DeletionFailure.exception(
                    DeletionFailureStage.STATE_READ,
                    failure,
                ),
            )
        }
        val attempt = when (priorState) {
            DeletionOperationState.NotStarted -> 1
            is DeletionOperationState.Pending -> priorState.attempt + 1
            is DeletionOperationState.Completed -> priorState.attempt + 1
            is DeletionOperationState.Failed -> priorState.attempt + 1
        }
        try {
            stateStore.write(DeletionOperationState.Pending(attempt))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return CompleteDeletionResult.Incomplete(
                attempt,
                allUnknown(),
                DeletionFailure.exception(DeletionFailureStage.STATE_PENDING, failure),
            )
        }

        val closeFailure = stopDatabaseAccess()
        if (closeFailure != null) {
            return fail(attempt, closeFailure, inspectResiduals())
        }

        var primaryFailure: DeletionFailure? = null
        cleaners.forEach { cleaner ->
            val failure = remove(cleaner)
            if (primaryFailure == null && failure != null) primaryFailure = failure
        }
        val inspection = inspectResiduals()
        if (primaryFailure == null) primaryFailure = inspection.failure
        if (inspection.residuals.isNotEmpty() || primaryFailure != null) {
            return fail(
                attempt,
                primaryFailure ?: DeletionFailure.rejected(
                    DeletionFailureStage.RESIDUAL_VERIFICATION,
                ),
                inspection,
            )
        }

        return try {
            stateStore.write(DeletionOperationState.Completed(attempt))
            CompleteDeletionResult.Completed(attempt)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            fail(
                attempt,
                DeletionFailure.exception(DeletionFailureStage.STATE_COMPLETION, failure),
                inspectResiduals(),
            )
        }
    }

    private suspend fun stopDatabaseAccess(): DeletionFailure? =
        try {
            when (databaseAccessStopper.stopAccess()) {
                ArtifactOperationResult.Removed -> null
                ArtifactOperationResult.NotRemoved -> DeletionFailure.rejected(
                    DeletionFailureStage.DATABASE_CLOSE,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DeletionFailure.exception(DeletionFailureStage.DATABASE_CLOSE, failure)
        }

    private suspend fun remove(cleaner: SensitiveArtifactCleaner): DeletionFailure? =
        try {
            when (cleaner.remove()) {
                ArtifactOperationResult.Removed -> null
                ArtifactOperationResult.NotRemoved -> DeletionFailure.rejected(
                    DeletionFailureStage.ARTIFACT_REMOVAL,
                    cleaner.kind,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DeletionFailure.exception(
                DeletionFailureStage.ARTIFACT_REMOVAL,
                failure,
                cleaner.kind,
            )
        }

    private suspend fun inspectResiduals(): ResidualInspection {
        val residuals = linkedSetOf<ResidualArtifact>()
        var primaryFailure: DeletionFailure? = null
        cleaners.forEach { cleaner ->
            try {
                if (cleaner.isPresent()) {
                    residuals += ResidualArtifact(cleaner.kind, ResidualCertainty.PRESENT)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                residuals += ResidualArtifact(cleaner.kind, ResidualCertainty.UNKNOWN)
                if (primaryFailure == null) {
                    primaryFailure = DeletionFailure.exception(
                        DeletionFailureStage.RESIDUAL_VERIFICATION,
                        failure,
                        cleaner.kind,
                    )
                }
            }
        }
        return ResidualInspection(residuals, primaryFailure)
    }

    private suspend fun fail(
        attempt: Long,
        primaryFailure: DeletionFailure,
        inspection: ResidualInspection,
    ): CompleteDeletionResult.Incomplete {
        var statePersistenceFailure: DeletionFailure? = null
        try {
            stateStore.write(DeletionOperationState.Failed(attempt))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            statePersistenceFailure = DeletionFailure.exception(
                DeletionFailureStage.STATE_FAILURE,
                failure,
            )
        }
        return CompleteDeletionResult.Incomplete(
            attempt,
            inspection.residuals,
            primaryFailure,
            statePersistenceFailure,
        )
    }

    private fun allUnknown(): Set<ResidualArtifact> =
        SensitiveArtifactKind.entries.mapTo(linkedSetOf()) {
            ResidualArtifact(it, ResidualCertainty.UNKNOWN)
        }

    private data class ResidualInspection(
        val residuals: Set<ResidualArtifact>,
        val failure: DeletionFailure?,
    )
}
