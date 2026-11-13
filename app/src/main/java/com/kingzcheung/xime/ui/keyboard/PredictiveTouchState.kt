package com.kingzcheung.xime.ui.keyboard

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.kingzcheung.xime.BuildConfig
import com.kingzcheung.xime.correction.CorrectionPriors
import com.kingzcheung.xime.keyboard.prediction.NextKeyModel
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.util.FileLogger
import com.kingzcheung.xime.viewmodel.KeyboardUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PredictiveTouchState(val router: PredictiveTouchRouter?, val debug: Boolean)

@Composable
internal fun rememberPredictiveTouchState(
    state: KeyboardUiState,
    ascii: Boolean,
    candidates: CandidateState,
    configVersion: Int,
    onCursorMove: ((Int) -> Unit)?,
): PredictiveTouchState {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(SettingsPreferences.isPredictiveTouchEnabled(context)) }
    var debug by remember { mutableStateOf(SettingsPreferences.isPredictiveTouchDebugEnabled(context)) }
    DisposableEffect(context) {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SettingsPreferences.KEY_PREDICTIVE_TOUCH_ENABLED) {
                enabled = SettingsPreferences.isPredictiveTouchEnabled(context)
            }
            if (key == SettingsPreferences.KEY_PREDICTIVE_TOUCH_DEBUG) {
                debug = SettingsPreferences.isPredictiveTouchDebugEnabled(context)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // 双拼、形码及第三方方案没有经过该编码模型验证，保持原触摸路径。
    val supported = ascii || state.currentSchemaId == "pinyin_simp"
    val active = enabled && supported && !state.isPasswordEditor && !state.isVoiceMode &&
        !state.quickSendFormFocused && !state.toolPanelInputFocused
    var model by remember(ascii) { mutableStateOf<NextKeyModel?>(null) }
    LaunchedEffect(active, ascii) {
        if (!active || model != null) return@LaunchedEffect
        model = withContext(Dispatchers.IO) {
            try {
                if (ascii) context.assets.open("english.txt").bufferedReader().use {
                    NextKeyModel.fromWords(it.lineSequence())
                } else NextKeyModel.pinyin()
            } catch (error: java.io.IOException) {
                FileLogger.e("PredictiveTouch", "模型加载失败，沿用固定触摸区域: ${error.javaClass.simpleName}")
                null
            }
        }
    }
    val prefix = if (ascii) candidates.pendingEnglishText else candidates.inputText
    val editing = candidates.preeditCaretPos >= 0 &&
        candidates.preeditCaretPos < candidates.preeditText.length
    val probabilities = remember(model, prefix, editing) {
        if (editing) emptyMap() else model?.predict(prefix).orEmpty()
    }
    val router = remember(active, ascii, state.currentSchemaId, state.inputSessionId, configVersion) {
        if (active) PredictiveTouchRouter() else null
    }
    val density = LocalDensity.current.density
    var personalStateReady by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (active) {
            withContext(Dispatchers.IO) {
                CorrectionPriors.init(context)
                CorrectionPriors.loadPersonalState()
            }
            personalStateReady = true
        }
    }
    SideEffect {
        router?.publishPrediction(prefix, candidates.preeditCaretPos, probabilities)
        // 内存快照；文件读取在后台，触摸裁决不触发JNI或IO。
        router?.calibrations = if (personalStateReady) CorrectionPriors.personalTouchPriors() else emptyMap()
        router?.density = density
        router?.onCursorMove = onCursorMove
    }
    DisposableEffect(router) { onDispose { router?.cancelAll() } }
    return PredictiveTouchState(router, BuildConfig.DEBUG && debug && active)
}

/** 与实际裁决共用 targetAt；覆盖层只绘制，不接收触摸。 */
internal fun DrawScope.drawPredictiveTouchRegions(router: PredictiveTouchRouter, toRoot: (Offset) -> Offset) {
    router.revision.value
    val step = 8f
    var y = 0f
    while (y < size.height) {
        var x = 0f
        while (x < size.width) {
            val key = router.targetAt(toRoot(Offset(x + step / 2, y + step / 2)))
            if (key != null) {
                val hue = ((key.code.code - 'a'.code) * 137.5f) % 360f
                drawRect(Color.hsv(hue, 0.7f, 0.9f, 0.22f), Offset(x, y), androidx.compose.ui.geometry.Size(step, step))
            }
            x += step
        }
        y += step
    }
}
