package com.kingzcheung.xime.ui.keyboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import com.kingzcheung.xime.viewmodel.KeyboardViewModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** 实际完整键盘：当前编码 → 模型 → 设置开关 → 同坐标边界命中 → 原按键回调。 */
class PredictiveKeyboardLayoutDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun personalConfirmedCodesChangeTheActualHitAndClearRestoresTheOriginalKey() = kotlinx.coroutines.runBlocking {
        val context = compose.activity
        val originalEnabled = SettingsPreferences.isPredictiveTouchEnabled(context)
        val store = com.kingzcheung.xime.keyboard.prediction.PersonalLanguageStore
        val file = java.io.File(context.filesDir, "prediction/personal_language.json")
        store.load(context); store.awaitIdle()
        val original = file.takeIf { it.exists() }?.readBytes()
        try {
            store.clear(context)
            repeat(64) { store.observeConfirmed("pinyin_simp", true, "zhong") }
            store.awaitIdle()
            SettingsPreferences.setPredictiveTouchEnabled(context, true)
            val output = mutableListOf<String>()
            val state = mutableStateOf(KeyboardUiState(currentSchemaId = "pinyin_simp", inputSessionId = 1))
            val model = KeyboardViewModel(context.application)
            compose.setContent {
                MaterialTheme {
                    KeyboardLayout(onKeyPress = { output += it }, viewModel = model,
                        callbacks = KeyboardCallbacks(onKeyPress = { key, _ -> output += key }, onCandidateSelect = {}),
                        uiState = state.value, isAsciiMode = true,
                        candidateState = CandidateState(pendingEnglishText = "zhon"),
                        modifier = Modifier.size(360.dp, 260.dp).testTag("personalKeyboard"))
                }
            }
            compose.mainClock.advanceTimeBy(1_000); Thread.sleep(500); compose.waitForIdle()
            val f = compose.onNode(hasText("f", ignoreCase = true) and hasClickAction()).fetchSemanticsNode().boundsInRoot
            val g = compose.onNode(hasText("g", ignoreCase = true) and hasClickAction()).fetchSemanticsNode().boundsInRoot
            val root = compose.onNodeWithTag("personalKeyboard").fetchSemanticsNode().boundsInRoot
            val point = Offset((f.right + g.left) / 2 - 1 - root.left, f.center.y - root.top)
            compose.onNodeWithTag("personalKeyboard").performTouchInput { down(point); up() }
            compose.runOnIdle { assertEquals(listOf("g"), output) }
            store.clear(context)
            compose.runOnIdle { state.value = state.value.copy(inputSessionId = 2) }
            compose.mainClock.advanceTimeBy(1_000); Thread.sleep(500); compose.waitForIdle()
            compose.onNodeWithTag("personalKeyboard").performTouchInput { down(point); up() }
            compose.runOnIdle { assertEquals(listOf("g", "f"), output) }
        } finally {
            SettingsPreferences.setPredictiveTouchEnabled(context, originalEnabled)
            store.clear(context)
            if (original != null) file.writeBytes(original)
        }
    }

    @Test fun sameEdgeCoordinateChangesFromFToGOnlyWhenPredictionEnabled() {
        val context = compose.activity
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val hadValue = prefs.contains(SettingsPreferences.KEY_PREDICTIVE_TOUCH_ENABLED)
        val oldValue = SettingsPreferences.isPredictiveTouchEnabled(context)
        val hadDebug = prefs.contains(SettingsPreferences.KEY_PREDICTIVE_TOUCH_DEBUG)
        val oldDebug = SettingsPreferences.isPredictiveTouchDebugEnabled(context)
        SettingsPreferences.setPredictiveTouchEnabled(context, true)
        SettingsPreferences.setPredictiveTouchDebugEnabled(context, true)
        try {
            val output = mutableListOf<String>()
            val pressed = mutableListOf<String>()
            val candidates = mutableStateOf(CandidateState(inputText = "zhon"))
            val viewModel = KeyboardViewModel(context.application)
            val onKey: (String) -> Unit = { output += it }
            compose.setContent {
                MaterialTheme {
                    KeyboardLayout(
                        onKeyPress = onKey, viewModel = viewModel,
                        callbacks = KeyboardCallbacks(
                            onKeyPress = { key, _ -> onKey(key) },
                            onCandidateSelect = {}, onKeyPressDown = { pressed += it },
                        ),
                        uiState = KeyboardUiState(currentSchemaId = "pinyin_simp", inputSessionId = 1),
                        isAsciiMode = false, candidateState = candidates.value,
                        modifier = Modifier.size(360.dp, 260.dp).testTag("keyboard"),
                    )
                }
            }
            compose.waitForIdle()
            // 等待后台模型加载完成；键盘的候选输入固定，坐标在整个比较中不变。
            compose.mainClock.advanceTimeBy(1_000)
            Thread.sleep(500)
            compose.waitForIdle()
            val f = compose.onNode(hasText("F") and hasClickAction()).fetchSemanticsNode().boundsInRoot
            val g = compose.onNode(hasText("G") and hasClickAction()).fetchSemanticsNode().boundsInRoot
            val root = compose.onNodeWithTag("keyboard").fetchSemanticsNode().boundsInRoot
            val edge = Offset((f.right + g.left) / 2f - 1f - root.left, f.center.y - root.top)
            compose.onNodeWithTag("keyboard").performTouchInput { down(edge); up() }
            compose.runOnIdle { assertEquals(listOf("g"), output); assertEquals(listOf("g"), pressed) }
            compose.runOnIdle { SettingsPreferences.setPredictiveTouchEnabled(context, false) }
            compose.waitForIdle()
            compose.onNodeWithTag("keyboard").performTouchInput { down(edge); up() }
            compose.runOnIdle { assertEquals(listOf("g", "f"), output); assertEquals(listOf("g", "f"), pressed) }
        } finally {
            if (hadValue) SettingsPreferences.setPredictiveTouchEnabled(context, oldValue)
            else prefs.edit().remove(SettingsPreferences.KEY_PREDICTIVE_TOUCH_ENABLED).apply()
            if (hadDebug) SettingsPreferences.setPredictiveTouchDebugEnabled(context, oldDebug)
            else prefs.edit().remove(SettingsPreferences.KEY_PREDICTIVE_TOUCH_DEBUG).apply()
        }
    }
}
