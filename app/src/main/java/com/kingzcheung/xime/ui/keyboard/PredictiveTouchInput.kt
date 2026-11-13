package com.kingzcheung.xime.ui.keyboard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

internal val LocalPredictiveTouchRouter = compositionLocalOf<PredictiveTouchRouter?> { null }
internal val LocalPredictivePointers = compositionLocalOf { mutableSetOf<PointerId>() }
private val keyIds = AtomicLong()

internal fun Modifier.legacyKeyPointerInput(
    routed: Boolean,
    vararg keys: Any?,
    block: suspend PointerInputScope.() -> Unit,
): Modifier = if (routed) this else pointerInput(*keys, block = block)

/** 登记完整动作，不向相邻 Compose 节点伪造或重发 MotionEvent。 */
@Composable
internal fun predictiveKeyModifier(
    code: Char?,
    compact: Boolean,
    pressText: String?,
    swipeText: String?,
    swipeDownText: String?,
    longPressItems: List<String>?,
    setPressed: (Boolean) -> Unit,
    onState: ((SwipeState, Rect) -> Unit)?,
    onPress: (() -> Unit)?,
    onRelease: (() -> Unit)?,
    onClick: () -> Unit,
    onSwipeUp: ((String) -> Unit)?,
    onSwipeDown: ((String) -> Unit)?,
    onSwipeLeft: (() -> Unit)?,
    onSwipeRight: (() -> Unit)?,
    onLongPress: ((String) -> Unit)?,
    longPressValue: ((String) -> String?)?,
): Modifier {
    val router = LocalPredictiveTouchRouter.current
    val id = remember { keyIds.incrementAndGet() }
    var bounds by remember { mutableStateOf(Rect.Zero) }
    var scale by remember { mutableStateOf(1f) }
    val density = LocalDensity.current.density
    val view = LocalView.current
    DisposableEffect(router, code) {
        onDispose { router?.remove(id) }
    }
    if (router == null || code == null) return Modifier
    // 在组合阶段订阅实测几何，首帧定位后即可注册，不依赖其他状态碰巧触发重组。
    val keyBounds = bounds
    val keyScale = scale
    SideEffect {
        if (keyBounds.width > 0 && keyBounds.height > 0) router.register(
            PredictiveKey(
                id, code, keyBounds, pressText, swipeText, swipeDownText,
                longPressItems.orEmpty().toList(),
                (if (compact) 15f else 50f) * density * keyScale,
                (if (compact) 30f else 50f) * density * keyScale,
                setPressed, { state, rect -> onState?.invoke(state, rect) },
                { onPress?.invoke() }, { onRelease?.invoke() }, onClick,
                onSwipeUp, onSwipeDown, onSwipeLeft, onSwipeRight,
                { onLongPress?.invoke(it) },
                { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) },
                { selected, point, learnPersonal ->
                    val value = if (selected == null) code.toString() else longPressValue?.invoke(selected)
                    if (value != null) com.kingzcheung.xime.correction.KeyTapLogger.recordTap(
                        value, point.x, point.y, keyBounds, density, learnPersonal,
                    )
                },
            ),
        )
    }
    return Modifier.onGloballyPositioned {
        bounds = it.boundsInRoot()
        if (it.size.width > 0) scale = bounds.width / it.size.width
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.predictiveTouchInput(
    router: PredictiveTouchRouter?,
    toRoot: (Offset) -> Offset,
    ownedPointers: MutableSet<PointerId>,
): Modifier {
    if (router == null) return this
    return motionEventSpy { event ->
        if (event.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
            router.cancelAll()
            ownedPointers.clear()
        }
    }.pointerInput(router) {
        coroutineScope {
            val timers = mutableMapOf<Long, Job>()
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        for (change in event.changes) {
                            val id = change.id.value
                            val position = toRoot(change.position)
                            router.density = density * (toRoot(Offset(1f, 0f)) - toRoot(Offset.Zero)).getDistance()
                            if (change.changedToDownIgnoreConsumed() && !change.isConsumed) {
                                if (router.down(id, position)) {
                                    ownedPointers.add(change.id)
                                    timers[id] = launch { delay(400L); router.longPress(id) }
                                }
                            } else if (router.hasPointer(id)) {
                                // Compose 把 ACTION_CANCEL 转成已消费的释放事件，不能当正常 UP 提交。
                                if (change.isConsumed) {
                                    router.cancel(id)
                                } else {
                                    router.move(id, position)
                                    if (change.changedToUpIgnoreConsumed()) {
                                        timers.remove(id)?.cancel()
                                        router.up(id)
                                    }
                                }
                            }
                            if (change.id in ownedPointers) {
                                change.consume()
                                if (!change.pressed) ownedPointers.remove(change.id)
                            }
                            if (!router.hasPointer(id)) timers.remove(id)?.cancel()
                        }
                    }
                }
            } finally {
                timers.values.forEach { it.cancel() }
                router.cancelAll()
                ownedPointers.clear()
            }
        }
    }
}
