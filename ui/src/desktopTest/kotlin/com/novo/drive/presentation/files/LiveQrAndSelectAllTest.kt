package com.novo.drive.presentation.files

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.novo.drive.presentation.components.LiveQrScanner
import com.novo.drive.presentation.settings.SettingsClickRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class LiveQrAndSelectAllTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun `Desktop LiveQrScanner invokes onCancel immediately so callers never get stranded`() {
        var cancelled = false
        rule.setContent {
            MaterialTheme {
                LiveQrScanner(
                    onResult = {},
                    onCancel = { cancelled = true }
                )
            }
        }
        rule.waitForIdle()
        assertTrue("Desktop LiveQrScanner must invoke onCancel", cancelled)
    }

    @Test
    fun `selectAll filters 2nd vault items only when browsing hidden folder outside 2nd vault`() {
        val allIds = setOf("normal-hidden-1", "vault2-file-1", "vault2-file-2")
        val vault2Ids = setOf("vault2-file-1", "vault2-file-2")

        // Outside 2nd vault inside a hidden folder: exclude 2nd vault IDs
        assertEquals(
            setOf("normal-hidden-1"),
            filterSecondVaultSelection(
                ids = allIds,
                secondVaultIds = vault2Ids,
                secondVault = false,
                isHiddenFolder = true
            )
        )

        // Inside 2nd vault (even if folder is hidden): keep 2nd vault IDs!
        assertEquals(
            allIds,
            filterSecondVaultSelection(
                ids = allIds,
                secondVaultIds = vault2Ids,
                secondVault = true,
                isHiddenFolder = true
            )
        )

        // Non-hidden folder: keep all IDs
        assertEquals(
            allIds,
            filterSecondVaultSelection(
                ids = allIds,
                secondVaultIds = vault2Ids,
                secondVault = false,
                isHiddenFolder = false
            )
        )
    }

    @Test
    fun `SettingsClickRow with null onClick has no clickable semantics`() {
        rule.setContent {
            MaterialTheme {
                SettingsClickRow(
                    title = "Connected · +8801700000000",
                    onClick = null
                )
            }
        }
        rule.onNodeWithText("Connected · +8801700000000").assertHasNoClickAction()
    }
}
