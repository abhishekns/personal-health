package com.abhishekns.personalhealth.core.foundation

@JvmInline
value class DiagnosticVersion private constructor(val value: String) {
    companion object {
        private val allowed = Regex("[0-9]+(?:\\.[0-9]+){0,3}")

        fun parse(value: String): DiagnosticVersion {
            require(allowed.matches(value)) { "Diagnostic versions must be numeric" }
            return DiagnosticVersion(value)
        }
    }
}

enum class DiagnosticHealthState {
    LOADING,
    READY,
    RECOVERY_REQUIRED,
}

enum class DiagnosticReasonCode {
    NONE,
    COMPLETE_DELETION_INCOMPLETE,
    RESTORE_STAGING_CLEANUP_FAILED,
    ENCRYPTED_STORAGE_UNAVAILABLE,
    UNEXPECTED_STARTUP_FAILURE,
}

data class LocalDiagnosticSnapshot(
    val appVersion: DiagnosticVersion,
    val schemaVersion: Int,
    val backupContainerVersion: Int,
    val deviceApiLevel: Int,
    val healthState: DiagnosticHealthState,
    val reasonCode: DiagnosticReasonCode,
    val storageReasonCode: StorageRecoveryCode?,
    val securityCapability: SecurityCapabilityClass,
    val aggregateRecordCount: Long?,
) {
    init {
        require(schemaVersion > 0)
        require(backupContainerVersion > 0)
        require(deviceApiLevel > 0)
        require(aggregateRecordCount == null || aggregateRecordCount >= 0)
        require(
            (healthState == DiagnosticHealthState.RECOVERY_REQUIRED) ==
                (reasonCode != DiagnosticReasonCode.NONE),
        ) {
            "A diagnostic reason is allowed only for an actionable recovery state"
        }
        require(
            healthState == DiagnosticHealthState.RECOVERY_REQUIRED ||
                storageReasonCode == null,
        ) {
            "A storage reason is allowed only for an actionable recovery state"
        }
    }
}

fun interface AggregateRecordCounter {
    suspend fun count(): Long?
}

class LocalDiagnosticsProvider(
    private val appVersion: DiagnosticVersion,
    private val schemaVersion: Int,
    private val backupContainerVersion: Int,
    private val deviceApiLevel: Int,
    private val startupState: () -> ApplicationStartupState,
    private val recordCounter: AggregateRecordCounter,
) {
    suspend fun preview(): LocalDiagnosticSnapshot {
        val startup = startupState()
        val diagnosticState = when (startup) {
            ApplicationStartupState.Loading -> DiagnosticHealthState.LOADING
            is ApplicationStartupState.Ready -> DiagnosticHealthState.READY
            is ApplicationStartupState.RecoveryRequired ->
                DiagnosticHealthState.RECOVERY_REQUIRED
        }
        val reason = when (startup) {
            ApplicationStartupState.Loading,
            is ApplicationStartupState.Ready,
            -> DiagnosticReasonCode.NONE
            is ApplicationStartupState.RecoveryRequired -> when (startup.reason) {
                StartupRecoveryReason.COMPLETE_DELETION_INCOMPLETE ->
                    DiagnosticReasonCode.COMPLETE_DELETION_INCOMPLETE
                StartupRecoveryReason.RESTORE_STAGING_CLEANUP_FAILED ->
                    DiagnosticReasonCode.RESTORE_STAGING_CLEANUP_FAILED
                StartupRecoveryReason.ENCRYPTED_STORAGE_UNAVAILABLE ->
                    DiagnosticReasonCode.ENCRYPTED_STORAGE_UNAVAILABLE
                StartupRecoveryReason.UNEXPECTED_STARTUP_FAILURE ->
                    DiagnosticReasonCode.UNEXPECTED_STARTUP_FAILURE
            }
        }
        return LocalDiagnosticSnapshot(
            appVersion = appVersion,
            schemaVersion = schemaVersion,
            backupContainerVersion = backupContainerVersion,
            deviceApiLevel = deviceApiLevel,
            healthState = diagnosticState,
            reasonCode = reason,
            storageReasonCode = (startup as? ApplicationStartupState.RecoveryRequired)
                ?.storageReason,
            securityCapability = (startup as? ApplicationStartupState.Ready)
                ?.securityCapability ?: SecurityCapabilityClass.UNKNOWN,
            aggregateRecordCount = if (startup is ApplicationStartupState.Ready) {
                recordCounter.count()
            } else {
                null
            },
        )
    }
}
