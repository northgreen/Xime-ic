package com.kingzcheung.xime.ui.keyboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictiveTouchRouterTest {
    private val events = mutableListOf<String>()
    private val a = KeyProbe(1, 'a', Rect(0f, 0f, 100f, 100f), events)
    private val b = KeyProbe(2, 'b', Rect(100f, 0f, 200f, 100f), events)
    private val router = PredictiveTouchRouter().apply {
        register(a.key)
        register(b.key)
    }

    @Test
    fun `rerouted tap is delivered but never becomes personal training truth`() {
        router.probabilities = mapOf('b' to 1f)
        router.down(10, Offset(80f, 50f))
        router.up(10)
        assertEquals(listOf("b:click"), events.filter { it.endsWith(":click") })
        assertEquals(listOf(false), b.learning)
        router.down(11, Offset(150f, 50f))
        router.up(11)
        assertEquals(listOf(false, true), b.learning)
        router.down(12, Offset(50f, 50f))
        router.cancel(12)
        assertTrue(a.learning.isEmpty())
    }

    @Test
    fun `unrelated recomposition cannot republish invalidated input context`() {
        router.publishPrediction("old", -1, mapOf('b' to 1f))
        router.down(10, Offset(95f, 50f))
        router.up(10)
        router.publishPrediction("old", -1, mapOf('b' to 1f))
        assertTrue(router.probabilities.isEmpty())
        assertEquals(a.key.id, router.targetAt(Offset(95f, 50f))?.id)
        router.publishPrediction("new", -1, mapOf('b' to 1f))
        assertEquals(b.key.id, router.targetAt(Offset(95f, 50f))?.id)
    }

    @Test
    fun `predicted B owns first frame feedback and final click at A edge`() {
        router.probabilities = mapOf('a' to 0.1f, 'b' to 0.9f)

        assertTrue(router.down(10, Offset(95f, 50f)))

        assertEquals(listOf("b:pressed:true", "b:state", "b:press"), events)
        assertEquals(listOf(true), b.pressed)
        assertEquals(SwipeState(isPressed = true, pressedText = "B"), b.states.single().first)
        assertEquals(b.key.bounds, b.states.single().second)
        assertTrue(a.states.isEmpty())
        assertTrue(a.pressed.isEmpty())
        router.up(10)
        assertEquals(listOf("b:pressed:false", "b:release", "b:state", "b:click"), events.takeLast(4))
        assertEquals(SwipeState(), b.states.last().first)
    }

    @Test
    fun `probability changes and motion after DOWN cannot retarget held pointer`() {
        router.probabilities = mapOf('b' to 1f)
        assertTrue(router.down(10, Offset(95f, 50f)))
        router.probabilities = mapOf('a' to 1f)
        assertEquals(a.key.id, router.targetAt(Offset(95f, 50f))?.id)

        router.move(10, Offset(90f, 50f))
        router.up(10)
        assertEquals(listOf("b:click"), events.filter { it.endsWith(":click") })
        assertFalse(events.any { it.startsWith("a:") })
    }

    @Test
    fun `same geometry registration preserves old callback snapshot and updates next DOWN`() {
        assertTrue(router.down(10, Offset(50f, 50f)))
        val replacement = KeyProbe(1, 'a', a.key.bounds, events, "new")
        router.register(replacement.key.copy(pressText = "NEW"))

        assertTrue(router.hasPointer(10))
        router.up(10)
        assertTrue("a:release" in events)
        assertTrue("a:click" in events)
        assertFalse(events.any { it.startsWith("new:") })

        assertTrue(router.down(11, Offset(50f, 50f)))
        assertEquals("NEW", replacement.states.single().first.pressedText)
        router.up(11)
        assertEquals(1, events.count { it == "new:click" })
    }

    @Test
    fun `long press items and callback remain DOWN snapshot after registration`() {
        router.down(10, Offset(50f, 50f))
        val replacement = KeyProbe(1, 'a', a.key.bounds, events, "new")
        router.register(replacement.key.copy(longPressItems = listOf("changed")))

        router.longPress(10)
        router.move(10, Offset(90f, 50f))
        router.up(10)

        assertEquals(1, events.count { it == "a:longFeedback" })
        assertEquals(1, events.count { it == "a:long:á" })
        assertFalse(events.any { it.startsWith("new:") || it.endsWith(":click") })
    }

    @Test
    fun `UP is terminal and repeated UP long press or motion does nothing`() {
        router.down(10, Offset(50f, 50f))
        router.up(10)
        val terminalEvents = events.toList()

        router.up(10)
        router.longPress(10)
        router.move(10, Offset(50f, -50f))

        assertFalse(router.hasPointer(10))
        assertEquals(terminalEvents, events)
        assertEquals(1, events.count { it == "a:release" })
        assertEquals(1, events.count { it == "a:click" })
    }

    @Test
    fun `consumed release cancels only its pointer without committing`() {
        router.down(10, Offset(50f, 50f))
        router.down(11, Offset(150f, 50f))
        router.cancel(10)
        assertFalse(router.hasPointer(10))
        assertTrue(router.hasPointer(11))
        router.up(10)
        router.up(11)
        assertEquals(listOf("b:click"), events.filter { it.endsWith(":click") })
        assertEquals(1, events.count { it == "a:release" })
    }

    @Test
    fun `CANCEL clears every pointer without click or long press commit`() {
        router.down(10, Offset(50f, 50f))
        router.down(11, Offset(150f, 50f))
        router.longPress(10)

        router.cancelAll()
        router.cancelAll()
        router.up(10)
        router.up(11)

        assertFalse(router.hasPointer(10))
        assertFalse(router.hasPointer(11))
        assertEquals(listOf(true, false), a.pressed)
        assertEquals(listOf(true, false), b.pressed)
        assertEquals(SwipeState(), b.states.last().first)
        assertEquals(1, events.count { it == "a:release" })
        assertEquals(1, events.count { it == "b:release" })
        assertFalse(events.any { it.endsWith(":click") || ":long:" in it })
    }

    @Test
    fun `long press publishes selection and commits selected item once without click`() {
        router.down(10, Offset(50f, 50f))
        router.longPress(10)
        assertEquals(listOf("à", "á", "â"), a.states.last().first.longPressItems)
        assertEquals(0, a.states.last().first.selectedLongPressIndex)

        router.move(10, Offset(90f, 50f))
        assertTrue(a.states.last().first.isLongPress)
        assertEquals(1, a.states.last().first.selectedLongPressIndex)
        router.up(10)
        router.up(10)

        assertEquals(1, events.count { it == "a:long:á" })
        assertFalse(events.any { it.endsWith(":click") || ":swipe:" in it })
    }

    @Test
    fun `motion before timeout prevents long press and a small jitter remains a tap`() {
        router.down(10, Offset(50f, 50f))
        router.move(10, Offset(54f, 53f))
        router.up(10)
        assertEquals(1, events.count { it == "a:click" })

        router.down(11, Offset(50f, 50f))
        router.move(11, Offset(56f, 50f))
        router.longPress(11)
        assertFalse(events.any { it == "a:longFeedback" })
        router.cancelAll()
    }

    @Test
    fun `all four bound swipe actions work without hint text and fire only once`() {
        val directions = listOf(
            "up" to Offset(50f, -10f), "down" to Offset(50f, 110f),
            "left" to Offset(-10f, 50f), "right" to Offset(110f, 50f),
        )
        for (hint in listOf(null, "")) for ((direction, end) in directions) {
            val probe = KeyProbe(1, 'a', a.key.bounds, mutableListOf())
            val isolated = PredictiveTouchRouter().apply {
                register(probe.key.copy(swipeText = hint, swipeDownText = hint))
            }
            isolated.down(10, Offset(50f, 50f))
            isolated.move(10, end)
            isolated.move(10, end)
            isolated.longPress(10)
            isolated.up(10)
            isolated.up(10)

            assertEquals("$direction with hint=$hint", listOf("a:swipe:$direction:"),
                probe.events.filter { ":swipe:" in it })
            assertFalse(probe.events.any { it.endsWith(":click") || ":long:" in it })
        }
    }

    @Test
    fun `display hint alone cannot create an unbound swipe action`() {
        router.register(a.key.copy(onSwipeUp = null, onSwipeDown = null))
        router.down(10, Offset(50f, 50f))
        router.move(10, Offset(50f, -10f))
        router.up(10)

        assertFalse(events.any { ":swipe:" in it })
        assertEquals(1, events.count { it == "a:click" })
    }

    @Test
    fun `custom horizontal binding takes priority over parent cursor gesture`() {
        val cursorMoves = mutableListOf<Int>()
        router.onCursorMove = { cursorMoves.add(it) }
        router.down(10, Offset(50f, 50f))
        router.move(10, Offset(120f, 50f))
        router.move(10, Offset(170f, 50f))
        router.up(10)

        assertEquals(listOf("a:swipe:right:"), events.filter { ":swipe:" in it })
        assertTrue(cursorMoves.isEmpty())
        assertFalse(events.any { it.endsWith(":click") })
    }

    @Test
    fun `parent cursor gesture releases feedback moves in steps and never clicks`() {
        val cursorMoves = mutableListOf<Int>()
        router.onCursorMove = { cursorMoves.add(it) }
        router.register(a.key.copy(onSwipeLeft = null, onSwipeRight = null))
        router.down(10, Offset(50f, 50f))
        router.move(10, Offset(120f, 50f))
        assertEquals(false, a.pressed.last())
        assertEquals(SwipeState(), a.states.last().first)
        router.move(10, Offset(170f, 50f))
        router.move(10, Offset(145f, 50f))
        router.longPress(10)
        router.up(10)

        assertEquals(listOf(2, -1), cursorMoves)
        assertFalse(events.any { it.endsWith(":click") || ":long:" in it || ":swipe:" in it })
    }

    @Test
    fun `cursor ownership is terminal even if subsequent motion becomes vertical`() {
        router.onCursorMove = {}
        router.register(a.key.copy(onSwipeLeft = null, onSwipeRight = null))
        router.down(10, Offset(50f, 50f))
        router.move(10, Offset(120f, 50f))
        router.move(10, Offset(120f, -100f))
        router.up(10)

        assertFalse("cursor-owned pointer must not dispatch a character action: $events",
            events.any { ":swipe:" in it || it.endsWith(":click") || ":long:" in it })
    }

    @Test
    fun `interleaved fingers commit independently and restore remaining bubble`() {
        router.down(10, Offset(50f, 50f))
        router.down(11, Offset(150f, 50f))
        router.up(11)

        assertTrue(router.hasPointer(10))
        assertFalse(router.hasPointer(11))
        assertEquals(SwipeState(isPressed = true, pressedText = "A"), a.states.last().first)
        assertEquals(a.key.bounds, a.states.last().second)
        router.longPress(10)
        router.move(10, Offset(90f, 50f))
        router.up(10)

        assertEquals(listOf("b:click", "a:long:á"), events.filter { it.endsWith(":click") || ":long:" in it })
        assertEquals(listOf(true, false), a.pressed)
        assertEquals(listOf(true, false), b.pressed)
    }

    @Test
    fun `two fingers on same key retain highlight until last UP and each click once`() {
        router.down(10, Offset(40f, 50f))
        router.down(11, Offset(60f, 50f))
        router.up(10)

        assertTrue(a.pressed.last())
        assertTrue(a.states.last().first.isPressed)
        assertTrue(router.hasPointer(11))
        router.up(11)
        router.up(10)
        router.up(11)

        assertEquals(listOf(true, true, true, false), a.pressed)
        assertEquals(2, events.count { it == "a:click" })
        assertEquals(2, events.count { it == "a:release" })
        assertEquals(SwipeState(), a.states.last().first)
    }

    @Test
    fun `uniform prediction preserves unequal rectangles and their half open boundary`() {
        router.register(a.key.copy(bounds = Rect(0f, 0f, 150f, 100f)))
        router.register(b.key.copy(bounds = Rect(150f, 0f, 180f, 100f)))
        router.probabilities = mapOf('a' to 0.5f, 'b' to 0.5f)

        assertEquals(a.key.id, router.targetAt(Offset(149f, 50f))?.id)
        assertEquals(b.key.id, router.targetAt(Offset(150f, 50f))?.id)
        assertNull(router.targetAt(Offset(180f, 50f)))
        router.down(10, Offset(149f, 50f))
        router.up(10)
        assertEquals(listOf("a:click"), events.filter { it.endsWith(":click") })
    }

    @Test
    fun `strong prediction cannot cross or fill a gap and missed DOWN creates no session`() {
        router.register(b.key.copy(bounds = Rect(110f, 0f, 200f, 100f)))
        router.probabilities = mapOf('b' to 1f)
        assertEquals(a.key.id, router.targetAt(Offset(99f, 50f))?.id)

        for (x in listOf(-1f, 100f, 105f, 109.99f, 200f)) {
            assertNull(router.targetAt(Offset(x, 50f)))
            assertFalse(router.down(10, Offset(x, 50f)))
            assertFalse(router.hasPointer(10))
            router.up(10)
        }
        assertTrue(events.isEmpty())
    }

    @Test
    fun `register geometry change cancels old sessions and allows fresh geometry`() {
        router.down(10, Offset(50f, 50f))
        router.down(11, Offset(150f, 50f))
        router.longPress(11)
        router.register(a.key.copy(bounds = Rect(0f, 0f, 90f, 100f)))

        assertFalse(router.hasPointer(10))
        assertFalse(router.hasPointer(11))
        router.up(10)
        router.up(11)
        assertFalse(events.any { it.endsWith(":click") || ":long:" in it })
        assertEquals(false, a.pressed.last())
        assertEquals(false, b.pressed.last())
        assertEquals(SwipeState(), b.states.last().first)

        router.down(12, Offset(50f, 50f))
        router.up(12)
        assertEquals(1, events.count { it == "a:click" })
    }

    @Test
    fun `source qualification is bound to actual dispatch and never leaks past the tap`() {
        val sources = mutableListOf<Boolean>()
        router.register(a.key.copy(onClick = { sources += com.kingzcheung.xime.keyboard.prediction.TapLearningSource.trusted }))
        router.register(b.key.copy(onClick = { sources += com.kingzcheung.xime.keyboard.prediction.TapLearningSource.trusted }))
        router.down(1, Offset(50f, 50f)); router.up(1)
        router.probabilities = mapOf('b' to 1f)
        router.down(2, Offset(95f, 50f)); router.up(2)
        assertEquals(listOf(true, false), sources)
        assertFalse(com.kingzcheung.xime.keyboard.prediction.TapLearningSource.trusted)
    }

    private class KeyProbe(
        id: Long,
        code: Char,
        bounds: Rect,
        val events: MutableList<String>,
        label: String = code.toString(),
    ) {
        val pressed = mutableListOf<Boolean>()
        val states = mutableListOf<Pair<SwipeState, Rect>>()
        val learning = mutableListOf<Boolean>()
        val key = PredictiveKey(
            id = id, code = code, bounds = bounds,
            pressText = code.uppercase(), swipeText = "hint up", swipeDownText = "hint down",
            longPressItems = listOf("à", "á", "â"),
            swipeThreshold = 50f, horizontalThreshold = 50f,
            setPressed = { pressed.add(it); events.add("$label:pressed:$it") },
            onState = { state, rect -> states.add(state to rect); events.add("$label:state") },
            onPress = { events.add("$label:press") },
            onRelease = { events.add("$label:release") },
            onClick = { events.add("$label:click") },
            onSwipeUp = { events.add("$label:swipe:up:$it") },
            onSwipeDown = { events.add("$label:swipe:down:$it") },
            onSwipeLeft = { events.add("$label:swipe:left:") },
            onSwipeRight = { events.add("$label:swipe:right:") },
            onLongPress = { events.add("$label:long:$it") },
            onLongPressFeedback = { events.add("$label:longFeedback") },
            recordTap = { _, _, learn -> learning.add(learn) },
        )
    }
}
