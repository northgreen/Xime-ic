package com.kingzcheung.xime.correction

import java.util.ArrayDeque
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalTouchStateTest {
    @Test
    fun `loaded history survives 128 new samples and save reload`() {
        val previous = parsePersonalOffsetState("""{"global":[0.1,0.2],"keys":{"a":[0.3,0.4],"z":[-0.2,0.1]},"sigma":[0.21,0.31]}""")
        val x = Array(26) { ArrayDeque<Float>() }
        val y = Array(26) { ArrayDeque<Float>() }
        repeat(128) { x[1].addLast(0.25f); y[1].addLast(0.35f) }
        val updated = updatePersonalOffsetState(previous, x, y)
        val reloaded = parsePersonalOffsetState(encodePersonalOffsetState(updated, 128, "legacy"))
        assertEquals(previous.global, reloaded.global)
        assertEquals(previous.sigmaX, reloaded.sigmaX)
        assertEquals(previous.sigmaY, reloaded.sigmaY)
        assertEquals(previous.keys['a'], reloaded.keys['a'])
        assertEquals(previous.keys['z'], reloaded.keys['z'])
        assertEquals(0.25f to 0.35f, reloaded.keys['b'])
    }

    @Test
    fun `untrustworthy new scale preserves history and sufficient data updates global`() {
        val previous = PersonalOffsetState(global = 0.1f to 0.2f, sigmaX = 0.21f, sigmaY = 0.31f)
        val x = Array(26) { ArrayDeque<Float>() }
        val y = Array(26) { ArrayDeque<Float>() }
        repeat(512) { val key = it % 2; x[key].addLast(0.25f); y[key].addLast(0.35f) }
        val state = updatePersonalOffsetState(previous, x, y)
        assertEquals(0.25f to 0.35f, state.global)
        assertEquals(previous.sigmaX, state.sigmaX)
        assertEquals(previous.sigmaY, state.sigmaY)
    }

    @Test
    fun `sigma only state survives save including one missing axis`() {
        val state = parsePersonalOffsetState("""{"sigma":[0.2,null]}""")
        val reloaded = parsePersonalOffsetState(encodePersonalOffsetState(state, 0, "legacy"))
        assertEquals(state, reloaded)
        assertTrue(reloaded.keys.isEmpty())
        assertNull(reloaded.global)
    }

    @Test
    fun `diagnostics distinguish missing malformed loaded and invalid fields without raw content`() {
        val reasons = mutableListOf<String>()
        parsePersonalOffsetState(null, reasons::add)
        parsePersonalOffsetState("secret malformed", reasons::add)
        parsePersonalOffsetState("""{"global":[9,0],"sigma":[0.1,0.9],"keys":{"secret":[0,0],"a":[9,0]}}""", reasons::add)
        assertTrue(reasons.containsAll(listOf("missing", "malformed", "loaded", "invalid global offset", "invalid sigma", "invalid key name", "invalid key offset")))
        assertFalse(reasons.any { it.contains("secret") })
    }

    @Test
    fun `continued sampling never pads or inflates retained samples`() {
        val windows = Array(26) { ArrayDeque<Float>() }
        repeat(4096) { index ->
            val window = windows[index % 2]
            window.addLast(if (index % 2 == 0) 0.2f else 0.4f)
            if (window.size > 256) window.removeFirst()
            if (index >= 512) {
                val pooled = pooledTouchSamples(windows)
                assertEquals(512, pooled.size)
                assertTrue(pooled.all { it == 0.2f || it == 0.4f })
                assertEquals(0.3f, touchMedian(pooled, 300), 0.00001f)
                assertEquals(0.14826f, touchRobustScale(pooled, 400), 0.00001f)
            }
        }
    }

    @Test
    fun `lifetime count cannot warm a single capped key globally`() {
        val windows = Array(26) { ArrayDeque<Float>() }
        repeat(4096) {
            windows[0].addLast(0.3f)
            if (windows[0].size > 256) windows[0].removeFirst()
        }
        val pooled = pooledTouchSamples(windows)
        assertEquals(256, pooled.size)
        assertEquals(0.3f, touchMedian(pooled), 0f)
        assertTrue(touchMedian(pooled, 300).isNaN())
        assertTrue(touchRobustScale(pooled, 400).isNaN())
    }

    @Test
    fun `statistics do not mutate caller samples and honor exact thresholds`() {
        val values = floatArrayOf(0.4f, 0.2f)
        assertEquals(0.3f, touchMedian(values, 2), 0.00001f)
        assertFalse(touchRobustScale(values, 2).isNaN())
        assertEquals(0.4f, values[0], 0f)
        assertTrue(touchMedian(floatArrayOf()).isNaN())
    }

    @Test
    fun `legacy file fields remain compatible and parsing is repeatable`() {
        val text = """{"unit":"legacy","n_taps":99999,"global":[0.1,-0.2],"keys":{"a":[0.2,0.3]},"sigma":[0.15,0.40]}"""
        val state = parsePersonalOffsetState(text)
        assertEquals(0.1f to -0.2f, state.global)
        assertEquals(mapOf('a' to (0.2f to 0.3f)), state.keys)
        assertEquals(0.15f, state.sigmaX)
        assertEquals(0.40f, state.sigmaY)
        assertEquals(state, parsePersonalOffsetState(text))
    }

    @Test
    fun `missing and malformed files yield empty state`() {
        for (text in listOf(null, "", "{", "null", "[]", "123")) {
            assertEquals(PersonalOffsetState(), parsePersonalOffsetState(text))
        }
    }

    @Test
    fun `invalid global pairs do not discard valid keys`() {
        for (global in listOf("[]", "[0.1]", "[{},0.2]", "[0.56,0]", "[0,-0.56]", "[\"NaN\",0]", "[1e100,0]")) {
            val state = parsePersonalOffsetState("""{"global":$global,"keys":{"a":[0.55,-0.55]}}""")
            assertNull(state.global)
            assertEquals(mapOf('a' to (0.55f to -0.55f)), state.keys)
        }
    }

    @Test
    fun `invalid keys are omitted so valid global remains their fallback`() {
        val state = parsePersonalOffsetState("""{"global":[0.1,0.2],"keys":{"a":[0.2],"b":[0.6,0],"c":[0,"Infinity"],"dd":[0,0],"A":[0,0],"z":[-0.55,0.55]}}""")
        assertEquals(0.1f to 0.2f, state.global)
        assertEquals(mapOf('z' to (-0.55f to 0.55f)), state.keys)
    }

    @Test
    fun `sigma axes independently require finite values within bounds`() {
        for (bad in listOf("0.149", "0.401", "-1", "1e100", "\"NaN\"", "{}", "null")) {
            val state = parsePersonalOffsetState("""{"sigma":[$bad,0.3]}""")
            assertNull(state.sigmaX)
            assertEquals(0.3f, state.sigmaY)
        }
        assertNull(parsePersonalOffsetState("""{"sigma":[0.2]}""").sigmaY)
        assertNull(parsePersonalOffsetState("{}").sigmaX)
    }

    @Test(expected = UnsupportedOperationException::class)
    fun `parsed key map cannot be mutated by a consumer`() {
        val state = parsePersonalOffsetState("""{"keys":{"a":[0.1,0.2]}}""")
        (state.keys as MutableMap<Char, Pair<Float, Float>>)['b'] = 0f to 0f
    }
}
