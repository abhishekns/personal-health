package com.abhishekns.personalhealth.core.foundation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AccessibleFoundationPresentationTest {
    @Test
    fun recoveryStatusHasPlainLanguageEquivalentAndNamedActions() {
        val presentation = AccessibleFoundationPresentation.startup(
            ApplicationStartupState.RecoveryRequired(
                reason = StartupRecoveryReason.COMPLETE_DELETION_INCOMPLETE,
                availableActions = setOf(
                    RecoveryAction.COMPLETE_RESET,
                    RecoveryAction.RETRY,
                ),
            ),
        )

        assertEquals(NonColorStatus.ACTION_REQUIRED, presentation.status)
        assertEquals(
            FoundationText.RECOVERY_DELETION_INCOMPLETE,
            presentation.description,
        )
        assertEquals(FoundationText.STATUS_RECOVERY_DESCRIPTION, presentation.liveRegionAnnouncement)
        assertEquals(2, presentation.actions.size)
        presentation.actions.forEach {
            assertTrue(it.label != it.contentDescription)
        }
        assertFalse(presentation.actions.first().destructive)
        assertTrue(presentation.actions.last().destructive)
    }

    @Test
    fun loadingAndReadyDoNotDependOnColorAlone() {
        val loading = AccessibleFoundationPresentation.startup(
            ApplicationStartupState.Loading,
        )
        val ready = AccessibleFoundationPresentation.startup(
            ApplicationStartupState.Ready(
                StorageInitialization.FIRST_USE,
                SecurityCapabilityClass.UNKNOWN,
            ),
        )

        assertEquals(NonColorStatus.IN_PROGRESS, loading.status)
        assertEquals(FoundationText.STATUS_LOADING_DESCRIPTION, loading.description)
        assertEquals(NonColorStatus.AVAILABLE, ready.status)
        assertEquals(FoundationText.STATUS_READY_DESCRIPTION, ready.description)
    }
}
