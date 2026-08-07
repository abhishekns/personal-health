package com.abhishekns.personalhealth.core.foundation

enum class FoundationText {
    STARTUP_LOADING,
    STARTUP_READY,
    RECOVERY_REQUIRED,
    RECOVERY_DATABASE_UNREADABLE,
    RECOVERY_KEY_UNAVAILABLE,
    RECOVERY_RESTORE_CLEANUP,
    RECOVERY_DELETION_INCOMPLETE,
    ACTION_RETRY,
    ACTION_COMPLETE_RESET,
    ACTION_DELETE_LOCAL_DATA,
    DELETE_CONFIRMATION_TITLE,
    DELETE_CONFIRMATION_SCOPE,
    DELETE_CONFIRMATION_EXTERNAL_BACKUPS,
    STATUS_LOADING_DESCRIPTION,
    STATUS_READY_DESCRIPTION,
    STATUS_RECOVERY_DESCRIPTION,
    RETRY_ACTION_DESCRIPTION,
    COMPLETE_RESET_ACTION_DESCRIPTION,
    DELETE_ACTION_DESCRIPTION,
}

enum class NonColorStatus {
    IN_PROGRESS,
    AVAILABLE,
    ACTION_REQUIRED,
}

data class AccessibleStatePresentation(
    val title: FoundationText,
    val description: FoundationText,
    val status: NonColorStatus,
    val liveRegionAnnouncement: FoundationText?,
    val actions: List<AccessibleActionPresentation>,
)

data class AccessibleActionPresentation(
    val action: RecoveryAction,
    val label: FoundationText,
    val contentDescription: FoundationText,
    val destructive: Boolean,
)

object AccessibleFoundationPresentation {
    fun startup(state: ApplicationStartupState): AccessibleStatePresentation = when (state) {
        ApplicationStartupState.Loading -> AccessibleStatePresentation(
            title = FoundationText.STARTUP_LOADING,
            description = FoundationText.STATUS_LOADING_DESCRIPTION,
            status = NonColorStatus.IN_PROGRESS,
            liveRegionAnnouncement = FoundationText.STATUS_LOADING_DESCRIPTION,
            actions = emptyList(),
        )
        is ApplicationStartupState.Ready -> AccessibleStatePresentation(
            title = FoundationText.STARTUP_READY,
            description = FoundationText.STATUS_READY_DESCRIPTION,
            status = NonColorStatus.AVAILABLE,
            liveRegionAnnouncement = FoundationText.STATUS_READY_DESCRIPTION,
            actions = emptyList(),
        )
        is ApplicationStartupState.RecoveryRequired -> AccessibleStatePresentation(
            title = FoundationText.RECOVERY_REQUIRED,
            description = state.description(),
            status = NonColorStatus.ACTION_REQUIRED,
            liveRegionAnnouncement = FoundationText.STATUS_RECOVERY_DESCRIPTION,
            actions = state.availableActions.sortedBy(RecoveryAction::ordinal).map {
                when (it) {
                    RecoveryAction.RETRY -> AccessibleActionPresentation(
                        action = it,
                        label = FoundationText.ACTION_RETRY,
                        contentDescription = FoundationText.RETRY_ACTION_DESCRIPTION,
                        destructive = false,
                    )
                    RecoveryAction.COMPLETE_RESET -> AccessibleActionPresentation(
                        action = it,
                        label = FoundationText.ACTION_COMPLETE_RESET,
                        contentDescription = FoundationText.COMPLETE_RESET_ACTION_DESCRIPTION,
                        destructive = true,
                    )
                }
            },
        )
    }

    private fun ApplicationStartupState.RecoveryRequired.description(): FoundationText =
        when (reason) {
            StartupRecoveryReason.COMPLETE_DELETION_INCOMPLETE ->
                FoundationText.RECOVERY_DELETION_INCOMPLETE
            StartupRecoveryReason.RESTORE_STAGING_CLEANUP_FAILED ->
                FoundationText.RECOVERY_RESTORE_CLEANUP
            StartupRecoveryReason.UNEXPECTED_STARTUP_FAILURE ->
                FoundationText.STATUS_RECOVERY_DESCRIPTION
            StartupRecoveryReason.ENCRYPTED_STORAGE_UNAVAILABLE ->
                when (storageReason) {
                    StorageRecoveryCode.DATABASE_UNREADABLE,
                    StorageRecoveryCode.DATABASE_MISSING,
                    StorageRecoveryCode.UNEXPECTED_DATABASE_ARTIFACTS,
                    StorageRecoveryCode.MIGRATION_OR_SCHEMA_INVALID,
                    StorageRecoveryCode.NATIVE_CIPHER_UNAVAILABLE,
                    -> FoundationText.RECOVERY_DATABASE_UNREADABLE
                    else -> FoundationText.RECOVERY_KEY_UNAVAILABLE
                }
        }
}
