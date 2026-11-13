package com.kingzcheung.xime.ui.keyboard

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 坐标注入实际 Compose pointerInput，覆盖命中链与反馈，而不只测回调函数。 */
@RunWith(AndroidJUnit4::class)
class PredictiveTouchDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val clicks = mutableListOf<String>()
    private val presses = mutableListOf<String>()
    private val states = mutableListOf<SwipeState>()
    private val router = PredictiveTouchRouter()
    private val overlayEnabled = mutableStateOf(false)
    private lateinit var overlayImage: androidx.compose.runtime.State<androidx.compose.ui.graphics.ImageBitmap?>

    private fun keyboard(compact: Boolean = false, longPress: Boolean = false, scale: Float = 1f, displayB: String = "b") {
        router.probabilities = mapOf('b' to 1f)
        compose.setContent {
            MaterialTheme {
                var coordinates by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
                val pointers = remember { mutableSetOf<androidx.compose.ui.input.pointer.PointerId>() }
                overlayImage = rememberPredictiveRegionImage(router, overlayEnabled.value, coordinates)
                CompositionLocalProvider(LocalPredictiveTouchRouter provides router) {
                    Box(
                        Modifier.size(200.dp, 100.dp)
                            .graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f) }
                            .onGloballyPositioned { coordinates = it }
                            .drawWithContent { drawContent(); drawPredictiveTouchRegions(overlayImage.value) }
                            .predictiveTouchInput(router, { point -> coordinates?.localToRoot(point) ?: point }, pointers)
                            .testTag("keys"),
                    ) {
                        Row(Modifier.fillMaxSize()) {
                            for (code in listOf('a', 'b')) {
                                val modifier = Modifier.weight(1f).testTag(code.toString())
                                if (compact) SwipeableKeyButtonLandscape(
                                    text = if (code == 'b') displayB else code.toString(), onClick = { clicks += code.toString() },
                                    backgroundColor = Color.White, textColor = Color.Black,
                                    modifier = modifier, predictiveCode = code,
                                    onPress = { presses += code.toString() },
                                    onSwipeStateChange = { state, _ -> states += state },
                                    onSwipe = { clicks += "$code:up" },
                                ) else SwipeableKeyButton(
                                    text = if (code == 'b') displayB else code.toString(), onClick = { clicks += code.toString() },
                                    backgroundColor = Color.White, textColor = Color.Black,
                                    modifier = modifier, predictiveCode = code,
                                    onPress = { presses += code.toString() },
                                    onSwipeStateChange = { state, _ -> states += state },
                                    onSwipe = { clicks += "$code:up" },
                                    longPressItems = if (longPress) listOf("1", "2") else null,
                                    onLongPressSelect = { clicks += "$code:$it" },
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val aBounds = compose.onNodeWithTag("a").fetchSemanticsNode().boundsInRoot
        val rootBounds = compose.onNodeWithTag("keys").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle {
            assertEquals("registered target: a=$aBounds parent=$rootBounds", 'a', router.targetAt(aBounds.center)?.code)
        }
    }

    @Test fun edgeRoutesFirstFeedbackAndHighlightToPredictedKey() {
        keyboard()
        val b = compose.onNodeWithTag("b")
        val before = b.captureToImage().toPixelMap()
        val beforeColor = before[before.width / 2, before.height / 3]
        compose.onNodeWithTag("keys").performTouchInput {
            down(Offset(width * 0.475f, height * 0.5f))
        }
        compose.runOnIdle {
            assertEquals(listOf("b"), presses)
            assertEquals("b", states.first { it.isPressed }.pressedText)
            assertTrue(clicks.isEmpty())
        }
        val pressed = b.captureToImage().toPixelMap()
        assertNotEquals(beforeColor, pressed[pressed.width / 2, pressed.height / 3])
        compose.onNodeWithTag("keys").performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf("b"), clicks); assertEquals(SwipeState(), states.last()) }
    }

    @Test fun debugImageIsReusedForPressedFramesAndInvalidatedForPredictionAndToggle() {
        overlayEnabled.value = true
        keyboard()
        compose.waitUntil(5_000) { overlayImage.value != null }
        val first = overlayImage.value
        compose.onNodeWithTag("keys").performTouchInput { down(Offset(width * 0.475f, height * 0.5f)) }
        repeat(8) { compose.mainClock.advanceTimeByFrame(); compose.onNodeWithTag("keys").captureToImage() }
        compose.runOnIdle {
            org.junit.Assert.assertSame("Pressed redraws must not rebuild the region texture", first, overlayImage.value)
            assertEquals(listOf("b"), presses)
            assertTrue(clicks.isEmpty())
        }
        compose.onNodeWithTag("keys").performTouchInput { up() }
        compose.waitUntil(5_000) { overlayImage.value != null && overlayImage.value !== first }
        compose.runOnIdle { assertEquals(listOf("b"), clicks); overlayEnabled.value = false }
        compose.waitForIdle()
        compose.runOnIdle { org.junit.Assert.assertNull(overlayImage.value) }
    }

    @Test fun customDisplayLabelNeverBecomesNativeOrLearningLetterIdentity() {
        val logger = com.kingzcheung.xime.correction.KeyTapLogger
        val logField = logger.javaClass.getDeclaredField("logFile").apply { isAccessible = true }
        val executor = logger.javaClass.getDeclaredField("executor").apply { isAccessible = true }
            .get(logger) as java.util.concurrent.ExecutorService
        val previousFile = logField.get(logger)
        val previousEnabled = logger.enabled
        val file = java.io.File.createTempFile("actual-letter-", ".jsonl", compose.activity.cacheDir)
        executor.submit {}.get()
        try {
            logField.set(logger, file)
            logger.enabled = true
            keyboard(displayB = "显示标签")
            compose.onNodeWithTag("keys").performTouchInput {
                down(Offset(width * 0.40f, height * 0.5f)); up()
            }
            executor.submit {}.get()
            val record = kotlinx.serialization.json.Json.parseToJsonElement(file.readLines().single()).toString()
            assertTrue(record, record.contains("\"key\":\"b\""))
            assertTrue(record, record.contains("\"learn\":false"))
            assertEquals(listOf("b"), clicks)
        } finally {
            executor.submit {}.get()
            logger.enabled = previousEnabled
            logField.set(logger, previousFile)
            file.delete()
        }
    }

    @Test fun deeperEdgeExpandsButQuarterWidthAndKeyCenterRemainProtected() {
        keyboard()
        // x=0.40位于A内20%深度，旧10%规则不可达。
        compose.onNodeWithTag("keys").performTouchInput {
            down(Offset(width * 0.40f, height * 0.5f)); up()
        }
        compose.runOnIdle { router.probabilities = mapOf('b' to 1f) }
        compose.onNodeWithTag("keys").performTouchInput {
            // 留出像素取整余量，严格边界由纯函数测试覆盖。
            down(Offset(width * 0.37f, height * 0.5f)); up()
        }
        compose.runOnIdle {
            assertEquals(listOf("b", "a"), clicks)
            assertEquals(listOf("b", "a"), presses)
        }
    }

    @Test fun personalOffsetChangesActualSamePointAndUniformPriorStillFallsBack() {
        keyboard()
        fun weights() { router.probabilities = mapOf('a' to 0.3f, 'b' to 0.7f) }
        fun tap() = compose.onNodeWithTag("keys").performTouchInput {
            down(Offset(width * 0.45f, height * 0.5f)); up()
        }
        compose.runOnIdle { weights() }
        tap()
        compose.runOnIdle {
            weights()
            router.calibrations = mapOf('b' to com.kingzcheung.xime.keyboard.prediction.TouchCalibration(offsetX = -0.2f))
        }
        tap()
        compose.runOnIdle { router.probabilities = mapOf('a' to 0.5f, 'b' to 0.5f) }
        tap()
        compose.runOnIdle { assertEquals(listOf("a", "b", "a"), clicks); assertEquals(clicks, presses) }
    }

    @Test fun uniformPredictionPreservesOriginalEdge() {
        keyboard()
        compose.runOnIdle { router.probabilities = mapOf('a' to 0.5f, 'b' to 0.5f) }
        compose.onNodeWithTag("keys").performTouchInput {
            down(Offset(width * 0.475f, height * 0.5f)); up()
        }
        compose.runOnIdle { assertEquals(listOf("a"), presses); assertEquals(listOf("a"), clicks) }
    }

    @Test fun heldPointerDoesNotFollowUpdatedPrediction() {
        keyboard()
        compose.onNodeWithTag("keys").performTouchInput { down(Offset(width * 0.475f, height * 0.5f)) }
        compose.runOnIdle { router.probabilities = mapOf('a' to 1f) }
        compose.onNodeWithTag("keys").performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf("b"), clicks) }
    }

    @Test fun compactSwipeWithoutHintBelongsToPredictedKeyAndDoesNotAlsoTap() {
        keyboard(compact = true)
        compose.onNodeWithTag("keys").performTouchInput {
            down(Offset(width * 0.475f, height * 0.7f))
            moveTo(Offset(width * 0.475f, height * 0.1f))
            up()
        }
        compose.runOnIdle { assertEquals(listOf("b:up"), clicks) }
    }

    @Test fun interleavedPointersEachCommitExactlyOnce() {
        keyboard()
        compose.onNodeWithTag("keys").performTouchInput {
            down(0, Offset(width * 0.25f, height * 0.5f))
            down(1, Offset(width * 0.75f, height * 0.5f))
            up(1)
            up(0)
        }
        compose.runOnIdle { assertEquals(listOf("b", "a"), clicks); assertEquals(SwipeState(), states.last()) }
    }

    @Test fun cancelNeverCommitsAndClearsFeedback() {
        keyboard()
        compose.onNodeWithTag("keys").performTouchInput {
            down(Offset(width * 0.475f, height * 0.5f)); cancel()
        }
        compose.runOnIdle { assertTrue("CANCEL must not commit: $clicks", clicks.isEmpty()); assertEquals(SwipeState(), states.last()) }
    }

    @Test fun scaledFloatingGeometryUsesTransformedCoordinates() {
        keyboard(scale = 0.75f)
        compose.onNodeWithTag("keys").performTouchInput {
            down(Offset(width * 0.475f, height * 0.5f)); up()
        }
        compose.runOnIdle { assertEquals(listOf("b"), clicks) }
    }

    @Test fun predictedLongPressShowsAndCommitsItsOwnItemsWithoutTap() {
        keyboard(longPress = true)
        compose.onNodeWithTag("keys").performTouchInput { down(Offset(width * 0.475f, height * 0.5f)) }
        compose.waitUntil(3_000) { states.any { it.isLongPress } }
        compose.runOnIdle { assertEquals(listOf("1", "2"), states.last { it.isLongPress }.longPressItems) }
        compose.onNodeWithTag("keys").performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf("b:1"), clicks); assertEquals(SwipeState(), states.last()) }
    }

    @Test fun twentySixKeyHitTestReportsDeviceLatency() {
        val geometry = ('a'..'z').mapIndexed { index, code ->
            com.kingzcheung.xime.keyboard.prediction.TouchKey(
                index.toLong(), code, index * 100f, 0f, (index + 1) * 100f, 100f,
            )
        }
        val weights = mapOf('g' to 1f)
        repeat(1_000) { com.kingzcheung.xime.keyboard.prediction.PredictiveHitTest.resolve(599f, 50f, geometry, weights) }
        val durations = LongArray(1_000) {
            val start = System.nanoTime()
            assertEquals(6L, com.kingzcheung.xime.keyboard.prediction.PredictiveHitTest.resolve(599f, 50f, geometry, weights))
            System.nanoTime() - start
        }.sorted()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendStatus(
            0, android.os.Bundle().apply {
                putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT,
                    "PredictiveHitTest 26 keys p50=${durations[500]}ns p95=${durations[950]}ns\n")
            },
        )
        assertTrue("p95=${durations[950]}ns", durations[950] < 1_000_000L)
    }
}
