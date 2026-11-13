package com.kingzcheung.xime.ui.keyboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** 每次instrumentation新进程从外部种入的旧格式文件加载，再注入相同触点。 */
class PersistedPersonalTouchDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun savedCalibrationChangesRealTouchAfterProcessRestart() {
        val context = compose.activity
        val oldEnabled = SettingsPreferences.isPredictiveTouchEnabled(context)
        SettingsPreferences.setPredictiveTouchEnabled(context, true)
        try {
            var observed: PredictiveTouchRouter? = null
            val output = mutableListOf<String>()
            val pressed = mutableListOf<String>()
            compose.setContent {
                MaterialTheme {
                    val touch = rememberPredictiveTouchState(
                        KeyboardUiState(currentSchemaId = "pinyin_simp", inputSessionId = 1),
                        false, CandidateState(inputText = "n"), 0, null,
                    )
                    SideEffect { observed = touch.router }
                    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                    val pointers = remember { mutableSetOf<androidx.compose.ui.input.pointer.PointerId>() }
                    CompositionLocalProvider(LocalPredictiveTouchRouter provides touch.router) {
                        Box(
                            Modifier.size(200.dp, 100.dp)
                                .onGloballyPositioned { coordinates = it }
                                .predictiveTouchInput(touch.router, { coordinates?.localToRoot(it) ?: it }, pointers)
                                .testTag("persisted"),
                        ) {
                            Row(Modifier.fillMaxSize()) {
                                for (code in listOf('a', 'b')) {
                                    SwipeableKeyButton(
                                        text = code.toString(), onClick = { output += code.toString() },
                                        backgroundColor = Color.White, textColor = Color.Black,
                                        modifier = Modifier.weight(1f), predictiveCode = code,
                                        onPress = { pressed += code.toString() },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            compose.waitUntil(10_000) { observed?.calibrations?.containsKey('b') == true }
            val expected = InstrumentationRegistry.getArguments().getString("expectedKey") ?: "b"
            val expectedOffset = if (expected == "b") -0.2f else 0f
            compose.runOnIdle {
                assertEquals(expectedOffset, requireNotNull(observed).calibrations.getValue('b').offsetX, 0.0001f)
                requireNotNull(observed).probabilities = mapOf('a' to 0.3f, 'b' to 0.7f)
            }
            compose.onNodeWithTag("persisted").performTouchInput {
                down(Offset(width * 0.45f, height * 0.5f)); up()
            }
            compose.runOnIdle {
                assertEquals(listOf(expected), output)
                assertEquals(output, pressed)
            }
        } finally {
            SettingsPreferences.setPredictiveTouchEnabled(context, oldEnabled)
        }
    }
}
