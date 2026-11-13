package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.kingzcheung.xime.keyboard.prediction.PredictiveHitTest
import com.kingzcheung.xime.keyboard.prediction.TouchKey
import com.kingzcheung.xime.keyboard.prediction.PredictiveRegionSnapshot
import com.kingzcheung.xime.keyboard.prediction.TapLearningSource
import com.kingzcheung.xime.keyboard.prediction.TouchCalibration
import kotlin.math.abs

/** 动作在 DOWN 时快照，避免 Shift、预测或重组改变正在按住的键。 */
internal data class PredictiveKey(
    val id: Long,
    val code: Char,
    val bounds: Rect,
    val pressText: String?,
    val swipeText: String?,
    val swipeDownText: String?,
    val longPressItems: List<String>,
    val swipeThreshold: Float,
    val horizontalThreshold: Float,
    val setPressed: (Boolean) -> Unit,
    val onState: (SwipeState, Rect) -> Unit,
    val onPress: () -> Unit,
    val onRelease: () -> Unit,
    val onClick: () -> Unit,
    val onSwipeUp: ((String) -> Unit)?,
    val onSwipeDown: ((String) -> Unit)?,
    val onSwipeLeft: (() -> Unit)?,
    val onSwipeRight: (() -> Unit)?,
    val onLongPress: (String) -> Unit,
    val onLongPressFeedback: () -> Unit,
    val recordTap: (String?, Offset, Boolean) -> Unit = { _, _, _ -> },
)

/** 只处理登记的字母键；其他区域仍走现有组件自己的触摸路径。 */
internal class PredictiveTouchRouter {
    private data class Press(
        val key: PredictiveKey,
        val origin: Offset,
        val learnPersonal: Boolean,
        var dx: Float = 0f,
        var dy: Float = 0f,
        var selected: Int = 0,
        var longPress: Boolean = false,
        var moved: Boolean = false,
        var swiped: Boolean = false,
        var cursor: Boolean = false,
        var cursorAnchor: Float = 0f,
        var cursorSteps: Int = 0,
    )

    private val keys = linkedMapOf<Long, PredictiveKey>()
    private var geometry = emptyList<TouchKey>()
    private val presses = linkedMapOf<Long, Press>()
    private var predictionContext: Pair<String, Int>? = null
    private var predictionInvalidated = false
    val revision = mutableStateOf(0)
    var probabilities: Map<Char, Float> by mutableStateOf(emptyMap())
    var calibrations: Map<Char, TouchCalibration> by mutableStateOf(emptyMap())
    var onCursorMove: ((Int) -> Unit)? = null
    var density: Float = 1f

    fun publishPrediction(input: String, caret: Int, weights: Map<Char, Float>) {
        val context = input to caret
        if (context != predictionContext) {
            predictionContext = context
            predictionInvalidated = false
        }
        if (!predictionInvalidated) probabilities = weights
    }

    private fun invalidatePrediction() {
        predictionInvalidated = true
        probabilities = emptyMap()
    }

    fun register(key: PredictiveKey) {
        val old = keys.put(key.id, key)
        if (old?.bounds != key.bounds || old?.code != key.code) {
            cancelAll()
            updateGeometry()
            revision.value++
        }
    }

    fun remove(id: Long) {
        if (keys.remove(id) != null) {
            cancelAll()
            updateGeometry()
            revision.value++
        }
    }

    fun targetAt(position: Offset): PredictiveKey? {
        return PredictiveHitTest.resolve(position.x, position.y, geometry, probabilities, calibrations)?.let(keys::get)
    }

    /** 在主线程快照数值，后台渲染不能读取可变路由器和按键动作。 */
    fun regionSnapshot(): PredictiveRegionSnapshot {
        revision.value
        return PredictiveRegionSnapshot(geometry, probabilities.toMap(), calibrations.toMap())
    }

    private fun updateGeometry() {
        geometry = keys.values.map {
            TouchKey(it.id, it.code, it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom)
        }
    }

    fun down(pointer: Long, position: Offset): Boolean {
        val key = targetAt(position) ?: return false
        val original = PredictiveHitTest.resolve(position.x, position.y, geometry, emptyMap())
        presses[pointer] = Press(key, position, learnPersonal = original == key.id)
        key.setPressed(true)
        key.onState(SwipeState(isPressed = true, pressedText = key.pressText), key.bounds)
        key.onPress()
        return true
    }

    fun hasPointer(pointer: Long): Boolean = pointer in presses

    fun longPress(pointer: Long) {
        val press = presses[pointer] ?: return
        if (press.moved || press.swiped || press.cursor || press.key.longPressItems.isEmpty()) return
        press.longPress = true
        press.key.onLongPressFeedback()
        publishLongPress(press)
    }

    fun move(pointer: Long, position: Offset) {
        val press = presses[pointer] ?: return
        press.dx = position.x - press.origin.x
        press.dy = position.y - press.origin.y
        if (abs(press.dx) > 5f * density || abs(press.dy) > 5f * density) press.moved = true
        if (press.longPress) {
            val width = press.key.bounds.width / press.key.longPressItems.size
            press.selected = (press.dx / width + if (press.key.longPressItems.size > 1) 0.5f else 0f)
                .toInt().coerceIn(0, press.key.longPressItems.lastIndex)
            publishLongPress(press)
            return
        }
        if (press.cursor) {
            moveCursor(press)
            return
        }
        if (press.swiped) return
        val horizontal = abs(press.dx) > abs(press.dy) * 1.1f
        val action = if (horizontal) {
            if (press.dx < 0) press.key.onSwipeLeft else press.key.onSwipeRight
        } else null
        if (horizontal && action != null && abs(press.dx) > press.key.horizontalThreshold) {
            press.swiped = true
            invalidatePrediction()
            action()
        } else if (!horizontal && abs(press.dy) > press.key.swipeThreshold) {
            val down = press.dy > 0
            val verticalAction = if (down) press.key.onSwipeDown else press.key.onSwipeUp
            if (verticalAction != null) {
                press.swiped = true
                invalidatePrediction()
                val text = if (down) press.key.swipeDownText else press.key.swipeText
                press.key.onState(SwipeState(isSwiping = text != null, swipeText = text, isSwipeDown = down), press.key.bounds)
                verticalAction(text.orEmpty())
            }
        } else if (horizontal && action == null && abs(press.dx) > abs(press.dy) * 4f && abs(press.dx) > 60f * density) {
            if (!press.cursor) {
                press.cursor = true
                press.cursorAnchor = press.dx
                press.key.setPressed(false)
                press.key.onState(SwipeState(), press.key.bounds)
            }
            moveCursor(press)
        }
    }

    fun up(pointer: Long) {
        val press = presses.remove(pointer) ?: return
        invalidatePrediction()
        clear(press)
        when {
            press.longPress -> {
                val selected = press.key.longPressItems[press.selected]
                press.key.recordTap(selected, press.origin - press.key.bounds.topLeft, false)
                press.key.onLongPress(selected)
            }
            !press.swiped && !press.cursor -> {
                press.key.recordTap(null, press.origin - press.key.bounds.topLeft, press.learnPersonal)
                TapLearningSource.withTap(press.learnPersonal) { press.key.onClick() }
            }
        }
    }

    private fun moveCursor(press: Press) {
        val steps = ((press.dx - press.cursorAnchor) / (25f * density)).toInt()
        if (steps != press.cursorSteps) {
            onCursorMove?.invoke(steps - press.cursorSteps)
            press.cursorSteps = steps
        }
    }

    fun cancel(pointer: Long) {
        val press = presses.remove(pointer) ?: return
        clear(press)
    }

    fun cancelAll() {
        val cancelled = presses.values.toList()
        presses.clear()
        cancelled.forEach(::clear)
    }

    private fun clear(press: Press) {
        val stillPressed = presses.values.any { it.key.id == press.key.id && !it.cursor }
        press.key.setPressed(stillPressed)
        press.key.onRelease()
        val remaining = presses.values.lastOrNull { !it.cursor }
        if (remaining == null) press.key.onState(SwipeState(), press.key.bounds)
        else if (remaining.longPress) publishLongPress(remaining)
        else remaining.key.onState(SwipeState(isPressed = true, pressedText = remaining.key.pressText), remaining.key.bounds)
    }

    private fun publishLongPress(press: Press) {
        press.key.onState(
            SwipeState(isPressed = true, isLongPress = true, longPressItems = press.key.longPressItems,
                selectedLongPressIndex = press.selected), press.key.bounds,
        )
    }
}
