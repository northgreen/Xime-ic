package com.kingzcheung.xime.ui.keyboard

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PredictiveTouchStateDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun unrelatedRecompositionCannotRestoreConsumedPrediction() {
        val context = compose.activity
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val hadValue = prefs.contains(SettingsPreferences.KEY_PREDICTIVE_TOUCH_ENABLED)
        val oldValue = SettingsPreferences.isPredictiveTouchEnabled(context)
        SettingsPreferences.setPredictiveTouchEnabled(context, true)
        try {
            val candidates = mutableStateOf(CandidateState(inputText = "zhon"))
            val redraw = mutableStateOf(0)
            var router: PredictiveTouchRouter? = null
            compose.setContent {
                Text("${redraw.value}")
                val state = rememberPredictiveTouchState(
                    KeyboardUiState(currentSchemaId = "pinyin_simp", inputSessionId = 1),
                    false, candidates.value, 0, null,
                )
                SideEffect { router = state.router }
            }
            compose.waitUntil(10_000) { router?.probabilities?.get('g')?.let { it > 0.4f } == true }
            compose.runOnIdle {
                val target = requireNotNull(router)
                target.register(key(1, 'f', Rect(0f, 0f, 100f, 100f)))
                target.register(key(2, 'g', Rect(100f, 0f, 200f, 100f)))
                assertTrue(target.targetAt(Offset(99f, 50f))?.code == 'g')
                target.down(0, Offset(99f, 50f))
                target.up(0)
                redraw.value++
            }
            compose.runOnIdle {
                assertTrue(requireNotNull(router).probabilities.isEmpty())
                assertTrue(requireNotNull(router).targetAt(Offset(99f, 50f))?.code == 'f')
                candidates.value = CandidateState(inputText = "zhonggu")
            }
            compose.waitUntil { router?.probabilities?.containsKey('o') == true }
        } finally {
            if (hadValue) SettingsPreferences.setPredictiveTouchEnabled(context, oldValue)
            else prefs.edit().remove(SettingsPreferences.KEY_PREDICTIVE_TOUCH_ENABLED).apply()
        }
    }

    @Test fun passwordAndUnsupportedSchemaNeverCreatePredictiveRouter() {
        val context = compose.activity
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val hadValue = prefs.contains(SettingsPreferences.KEY_PREDICTIVE_TOUCH_ENABLED)
        val oldValue = SettingsPreferences.isPredictiveTouchEnabled(context)
        SettingsPreferences.setPredictiveTouchEnabled(context, true)
        try {
            val state = mutableStateOf(KeyboardUiState(currentSchemaId = "pinyin_simp", isPasswordEditor = true))
            var observed: PredictiveTouchRouter? = null
            compose.setContent {
                val touch = rememberPredictiveTouchState(state.value, false, CandidateState(inputText = "zhon"), 0, null)
                SideEffect { observed = touch.router }
            }
            compose.runOnIdle {
                assertNull(observed)
                state.value = KeyboardUiState(currentSchemaId = "double_pinyin_flypy")
            }
            compose.runOnIdle {
                assertNull(observed)
                state.value = KeyboardUiState(currentSchemaId = "pinyin_simp")
            }
            compose.runOnIdle { assertNotNull(observed) }
        } finally {
            if (hadValue) SettingsPreferences.setPredictiveTouchEnabled(context, oldValue)
            else prefs.edit().remove(SettingsPreferences.KEY_PREDICTIVE_TOUCH_ENABLED).apply()
        }
    }

    private fun key(id: Long, code: Char, rect: Rect) = PredictiveKey(
        id, code, rect, code.toString(), null, null, emptyList(), 50f, 50f,
        {}, { _, _ -> }, {}, {}, {}, null, null, null, null, {}, {},
    )
}
