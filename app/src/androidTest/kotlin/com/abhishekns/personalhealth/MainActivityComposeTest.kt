package com.abhishekns.personalhealth

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityComposeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launcherReachesAccessibleHydrationAndDataToolsNavigation() {
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("add_hydration")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("add_hydration").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.nav_settings)).performClick()
        compose.onNodeWithTag("data_tools").assertIsDisplayed()
    }

    @Test
    fun invalidHydrationRetainsEditorAndShowsTechnicalRangeError() {
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("add_hydration")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("add_hydration").performClick()
        compose.onNodeWithTag("volume_input").performTextInput("0")
        compose.onNodeWithTag("save_hydration").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.validation_volume_range))
            .assertIsDisplayed()
        compose.onNodeWithTag("hydration_editor").assertIsDisplayed()
    }

    @Test
    fun backupPassphraseInputsClearAfterRequest() {
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("add_hydration")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(compose.activity.getString(R.string.nav_settings)).performClick()
        compose.onNodeWithTag("backup_passphrase").performTextInput("not-the-same-1")
        compose.onNodeWithTag("backup_passphrase_confirmation").performTextInput("not-the-same-2")
        compose.onNodeWithTag("create_backup").performClick()
        compose.onNodeWithTag("backup_passphrase").assertTextEquals("")
        compose.onNodeWithTag("backup_passphrase_confirmation").assertTextEquals("")
    }
}
