package com.abhishekns.personalhealth.core.foundation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class StorageInitialization {
    FIRST_USE,
    EXISTING,
}

enum class SecurityCapabilityClass {
    STRONGBOX,
    TRUSTED_HARDWARE,
    HARDWARE_BACKED,
    SOFTWARE,
    UNKNOWN,
}

enum class StorageRecoveryCode {
    WRAPPING_KEY_MISSING,
    KEY_ENVELOPE_MISSING,
    WRAPPING_KEY_INVALIDATED,
    KEYSTORE_UNAVAILABLE,
    KEY_STORAGE_UNAVAILABLE,
    KEY_ENVELOPE_INVALID,
    KEY_ENVELOPE_UNSUPPORTED,
    KEY_ENVELOPE_AUTHENTICATION_FAILED,
    DATABASE_UNREADABLE,
    DATABASE_MISSING,
    UNEXPECTED_DATABASE_ARTIFACTS,
    MIGRATION_OR_SCHEMA_INVALID,
    NATIVE_CIPHER_UNAVAILABLE,
}

sealed interface StorageOpenResult {
    data class Ready(
        val initialization: StorageInitialization,
        val securityCapability: SecurityCapabilityClass,
    ) : StorageOpenResult

    data class RecoveryRequired(val reason: StorageRecoveryCode) : StorageOpenResult
}

fun interface EncryptedStorageGateway {
    suspend fun open(): StorageOpenResult
}

sealed interface StagingRecoveryResult {
    data object Clean : StagingRecoveryResult

    data object CleanupFailed : StagingRecoveryResult
}

fun interface RestoreStagingRecovery {
    suspend fun recover(): StagingRecoveryResult
}

enum class StartupRecoveryReason {
    COMPLETE_DELETION_INCOMPLETE,
    RESTORE_STAGING_CLEANUP_FAILED,
    ENCRYPTED_STORAGE_UNAVAILABLE,
    UNEXPECTED_STARTUP_FAILURE,
}

sealed interface ApplicationStartupState {
    data object Loading : ApplicationStartupState

    data class Ready(
        val initialization: StorageInitialization,
        val securityCapability: SecurityCapabilityClass,
    ) : ApplicationStartupState

    data class RecoveryRequired(
        val reason: StartupRecoveryReason,
        val storageReason: StorageRecoveryCode? = null,
        val residualArtifacts: Set<ResidualArtifact> = emptySet(),
        val availableActions: Set<RecoveryAction>,
    ) : ApplicationStartupState
}

enum class RecoveryAction {
    RETRY,
    COMPLETE_RESET,
}

sealed interface CompleteResetActionResult {
    data object Cancelled : CompleteResetActionResult

    data class Attempted(
        val state: ApplicationStartupState,
    ) : CompleteResetActionResult
}

class ApplicationStartupOrchestrator(
    private val deletionService: CompleteLocalDataDeletionService,
    private val restoreStagingRecovery: RestoreStagingRecovery,
    private val encryptedStorageGateway: EncryptedStorageGateway,
) {
    private val operationLock = Mutex()
    private val mutableState = MutableStateFlow<ApplicationStartupState>(
        ApplicationStartupState.Loading,
    )
    val state: StateFlow<ApplicationStartupState> = mutableState.asStateFlow()

    suspend fun start() = operationLock.withLock {
        load()
    }

    suspend fun retry() = operationLock.withLock {
        load()
    }

    suspend fun completeReset(
        decision: DestructiveActionDecision,
    ): CompleteResetActionResult = operationLock.withLock {
        if (decision == DestructiveActionDecision.CANCEL) {
            return@withLock CompleteResetActionResult.Cancelled
        }
        mutableState.value = ApplicationStartupState.Loading
        when (val result = deletionService.delete()) {
            is CompleteDeletionResult.Completed -> loadAfterDeletion()
            is CompleteDeletionResult.Incomplete -> mutableState.value =
                deletionRecovery(result.residualArtifacts)
            CompleteDeletionResult.AlreadyInProgress -> mutableState.value =
                deletionRecovery(emptySet())
        }
        CompleteResetActionResult.Attempted(mutableState.value)
    }

    private suspend fun load() {
        mutableState.value = ApplicationStartupState.Loading
        try {
            when (val deletion = deletionService.retryIfRequired()) {
                null,
                is CompleteDeletionResult.Completed,
                -> loadAfterDeletion()
                is CompleteDeletionResult.Incomplete -> mutableState.value =
                    deletionRecovery(deletion.residualArtifacts)
                CompleteDeletionResult.AlreadyInProgress -> mutableState.value =
                    deletionRecovery(emptySet())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            mutableState.value = ApplicationStartupState.RecoveryRequired(
                reason = StartupRecoveryReason.UNEXPECTED_STARTUP_FAILURE,
                availableActions = setOf(
                    RecoveryAction.RETRY,
                    RecoveryAction.COMPLETE_RESET,
                ),
            )
        }
    }

    private suspend fun loadAfterDeletion() {
        if (restoreStagingRecovery.recover() == StagingRecoveryResult.CleanupFailed) {
            mutableState.value = ApplicationStartupState.RecoveryRequired(
                reason = StartupRecoveryReason.RESTORE_STAGING_CLEANUP_FAILED,
                availableActions = setOf(
                    RecoveryAction.RETRY,
                    RecoveryAction.COMPLETE_RESET,
                ),
            )
            return
        }
        mutableState.value = when (val storage = encryptedStorageGateway.open()) {
            is StorageOpenResult.Ready -> ApplicationStartupState.Ready(
                storage.initialization,
                storage.securityCapability,
            )
            is StorageOpenResult.RecoveryRequired ->
                ApplicationStartupState.RecoveryRequired(
                    reason = StartupRecoveryReason.ENCRYPTED_STORAGE_UNAVAILABLE,
                    storageReason = storage.reason,
                    availableActions = setOf(
                        RecoveryAction.RETRY,
                        RecoveryAction.COMPLETE_RESET,
                    ),
                )
        }
    }

    private fun deletionRecovery(
        residuals: Set<ResidualArtifact>,
    ) = ApplicationStartupState.RecoveryRequired(
        reason = StartupRecoveryReason.COMPLETE_DELETION_INCOMPLETE,
        residualArtifacts = residuals,
        availableActions = setOf(
            RecoveryAction.RETRY,
            RecoveryAction.COMPLETE_RESET,
        ),
    )
}
