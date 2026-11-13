package com.kingzcheung.xime.ui.keyboard

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.kingzcheung.xime.R
import com.kingzcheung.xime.i18n.tr
import com.kingzcheung.xime.keyboard.prediction.PersonalLanguageStore
import com.kingzcheung.xime.ui.settings.LayoutDisplaySettingsContent
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PersonalLanguageSettingsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun clearActionRequiresConfirmationAndActuallyClearsPersonalWeights() = runBlocking {
        val context = compose.activity
        check(context.packageName.endsWith(".predictivetest"))
        PersonalLanguageStore.load(context); PersonalLanguageStore.awaitIdle()
        val file = File(context.filesDir, "prediction/personal_language.json")
        val original = file.takeIf { it.exists() }?.readBytes()
        try {
            PersonalLanguageStore.clear(context)
            repeat(4) { PersonalLanguageStore.observeConfirmed("pinyin_simp", true, "hello") }
            PersonalLanguageStore.awaitIdle()
            assertTrue(file.exists())
            compose.setContent { MaterialTheme { LayoutDisplaySettingsContent(onBack = {}) } }
            val label = tr(R.string.s_clear_personal_prediction)
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNodeWithText(tr(R.string.s_clear_personal_prediction_description)).assertIsDisplayed()
            compose.onNodeWithText(tr(R.string.s_quxiao)).performClick()
            assertTrue("Cancelling must preserve personal data", file.exists())
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(5_000) { !file.exists() }
            PersonalLanguageStore.awaitIdle()
            val base = mapOf('l' to 0.1f, 'r' to 0.9f)
            assertEquals(base, PersonalLanguageStore.blend("pinyin_simp", true, "he", base))
        } finally {
            PersonalLanguageStore.clear(context)
            if (original != null) file.writeBytes(original)
        }
    }
}
