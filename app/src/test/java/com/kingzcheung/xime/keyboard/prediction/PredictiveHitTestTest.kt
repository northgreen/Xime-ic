package com.kingzcheung.xime.keyboard.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PredictiveHitTestTest {
    private val a = TouchKey(1, 'a', 0f, 0f, 100f, 100f)
    private val b = TouchKey(2, 'b', 100f, 0f, 200f, 100f)
    private val c = TouchKey(3, 'c', 0f, 100f, 100f, 200f)
    private val d = TouchKey(4, 'd', 100f, 100f, 200f, 200f)
    private val strongB = mapOf('a' to 0.1f, 'b' to 0.9f)

    @Test
    fun `fallback is first half open rectangle not nearest center`() {
        val keys = listOf(a.copy(right = 150f), b.copy(left = 150f, right = 180f), c, d)
        val fallbacks = listOf(
            emptyMap(), mapOf('a' to 0.25f, 'b' to 0.25f, 'c' to 0.25f, 'd' to 0.25f),
            mapOf('a' to 0.26f, 'b' to 0.25f, 'c' to 0.25f, 'd' to 0.24f),
        )
        for (weights in fallbacks) assertBaselineGrid(keys, weights)
        assertEquals(1L, resolve(149.99f, 50f, keys))
        assertEquals(2L, resolve(150f, 50f, keys))
        assertEquals(3L, resolve(50f, 100f, keys))
        assertNull(resolve(180f, 50f, keys))
        assertNull(resolve(50f, 200f, keys))
        assertEquals(1L, resolve(60f, 50f, listOf(a, a.copy(id = 5, left = 50f))))
    }

    @Test
    fun `stronger neighbor expands in all four directions only near edge`() {
        assertEquals(2L, resolve(95f, 50f, listOf(a, b), strongB))
        assertEquals(1L, resolve(105f, 50f, listOf(a, b), mapOf('a' to 0.9f, 'b' to 0.1f)))
        assertEquals(3L, resolve(50f, 95f, listOf(a, c), mapOf('a' to 0.1f, 'c' to 0.9f)))
        assertEquals(1L, resolve(50f, 105f, listOf(a, c), mapOf('a' to 0.9f, 'c' to 0.1f)))
        assertEquals(1L, resolve(85f, 50f, listOf(a, b), strongB))
        assertEquals(1L, resolve(95f, 50f, listOf(a, b), mapOf('a' to 0.4f, 'b' to 0.6f)))
        assertEquals(1L, resolve(95f, 50f, listOf(a, b), mapOf('a' to 0.9f, 'b' to 0.1f)))
    }

    @Test
    fun `twenty five percent cap uses smaller width or height and never moves centers`() {
        val narrow = b.copy(right = 120f)
        assertEquals(1L, resolve(95f, 50f, listOf(a, narrow), mapOf('b' to 1f)))
        assertEquals(2L, resolve(99f, 50f, listOf(a, narrow), mapOf('b' to 1f)))
        val short = c.copy(bottom = 120f)
        assertEquals(1L, resolve(50f, 95f, listOf(a, short), mapOf('c' to 1f)))
        assertEquals(3L, resolve(50f, 99f, listOf(a, short), mapOf('c' to 1f)))
        val keys = listOf(a, narrow, short, d)
        for (key in keys) {
            for (code in listOf('a', 'b', 'c', 'd')) {
                assertEquals(key.id, resolve((key.left + key.right) / 2, (key.top + key.bottom) / 2, keys, mapOf(code to 1f)))
            }
        }
    }

    @Test
    fun `original empty space cannot be captured even with singleton prediction`() {
        val keys = listOf(a, b.copy(left = 110f))
        for (x in listOf(-1f, 100f, 105f, 109.99f, 200f)) {
            assertNull(resolve(x, 50f, keys, mapOf('b' to 1f)))
        }
        assertNull(resolve(Float.NaN, 50f, keys, strongB))
        assertNull(resolve(Float.POSITIVE_INFINITY, 50f, keys, strongB))
        assertNull(resolve(10f, 10f, emptyList(), strongB))
    }

    @Test
    fun `invalid distributions entirely fall back rather than salvage valid entries`() {
        for (bad in listOf(-0.1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 1.1f)) {
            assertEquals(1L, resolve(99f, 50f, listOf(a, b), strongB + ('z' to bad)))
        }
        for (weights in listOf(
            emptyMap(), mapOf('b' to 0f), mapOf('b' to 0.01f),
            mapOf('a' to 0.5f, 'b' to 0.5f), mapOf('a' to 0.49f, 'b' to 0.51f),
            strongB + ('!' to 0.5f),
        )) {
            assertEquals(1L, resolve(99f, 50f, listOf(a, b), weights))
        }
    }

    @Test
    fun `singleton prediction can expand but unsupported or absent code cannot`() {
        assertEquals(2L, resolve(95f, 50f, listOf(a, b), mapOf('b' to 1f)))
        assertEquals(1L, resolve(95f, 50f, listOf(a, b), mapOf('z' to 1f)))
        assertEquals(1L, resolve(99f, 50f, listOf(a.copy(code = '1'), b), strongB))
        assertEquals(1L, resolve(99f, 50f, listOf(a, b.copy(code = '界')), mapOf('b' to 1f)))
        assertEquals(1L, resolve(99f, 50f, listOf(a, b.copy(code = null)), strongB))
        assertEquals(2L, resolve(101f, 50f, listOf(a, b.copy(code = null)), mapOf('a' to 1f)))
    }

    @Test
    fun `gaps even one float step and diagonal or remote keys are not neighbors`() {
        for (neighbor in listOf(b.copy(left = 100.001f), b.copy(left = Math.nextUp(100f)), b.copy(left = 210f, right = 310f), d)) {
            assertEquals(1L, resolve(99f, 99f, listOf(a, neighbor), mapOf(neighbor.code!! to 1f)))
        }
        assertEquals(1L, resolve(99f, 30f, listOf(a, b.copy(top = 40f)), strongB))
        // 共享边界仅给候选资格；其上角空间似然不足时不能强行改派。
        assertEquals(1L, resolve(99f, 40f, listOf(a, b.copy(top = 40f)), strongB))
        assertEquals(2L, resolve(99f, 65f, listOf(a, b.copy(top = 40f)), strongB))
        assertEquals(1L, resolve(99f, 90f, listOf(a, b.copy(bottom = 90f)), strongB))
    }

    @Test
    fun `function obstacles cannot be crossed even when letters touch behind them`() {
        val barrier = TouchKey(9, null, 98f, 0f, 102f, 60f)
        assertEquals(9L, resolve(99f, 50f, listOf(barrier, a, b), strongB))
        assertEquals(1L, resolve(97f, 50f, listOf(a, barrier, b), strongB))
        assertEquals(2L, resolve(97f, 70f, listOf(a, barrier, b), strongB))
        val verticalBarrier = barrier.copy(left = 0f, right = 60f, top = 98f, bottom = 102f)
        assertEquals(1L, resolve(50f, 97f, listOf(a, verticalBarrier, c), mapOf('c' to 1f)))
        val separator = TouchKey(8, null, 100f, 0f, 120f, 100f)
        assertEquals(1L, resolve(99f, 50f, listOf(a, separator, b.copy(left = 120f)), strongB))
    }

    @Test
    fun `corner competition uses spatial language score and stable key order`() {
        val weights = mapOf('a' to 0.1f, 'b' to 0.45f, 'c' to 0.45f)
        assertEquals(2L, resolve(99f, 99f, listOf(a, b, c, d), weights))
        assertEquals(3L, resolve(99f, 99f, listOf(a, c, b, d), weights))
        assertEquals(3L, resolve(98f, 99f, listOf(a, b, c, d), weights))
        assertEquals(2L, resolve(99f, 98f, listOf(a, b, c, d), weights))
        assertEquals(2L, resolve(99f, 99f, listOf(a, b, c, d), mapOf('a' to 0.1f, 'b' to 0.6f, 'c' to 0.3f)))
        assertEquals(2L, resolve(100f, 100f, listOf(a, b, c, d), weights))
        assertEquals(4L, resolve(100f, 100f, listOf(a, b, c, d)))
    }

    @Test
    fun `strong prior expands beyond old ten percent but never enters protected core`() {
        val weights = mapOf('b' to 1f)
        assertEquals(2L, resolve(80f, 50f, listOf(a, b), weights))
        assertEquals(2L, resolve(75.01f, 50f, listOf(a, b), weights))
        assertEquals(1L, resolve(75f, 50f, listOf(a, b), weights))
        assertEquals(1L, resolve(74.99f, 50f, listOf(a, b), weights))
    }

    @Test
    fun `personal sweet spot and scatter change same coordinate ownership`() {
        val weights = mapOf('a' to 0.3f, 'b' to 0.7f)
        fun hit(model: TouchCalibration) = PredictiveHitTest.resolve(90f, 50f, listOf(a, b), weights, mapOf('b' to model))
        assertEquals(1L, hit(TouchCalibration()))
        assertEquals(2L, hit(TouchCalibration(offsetX = -0.2f)))
        assertEquals(1L, hit(TouchCalibration(offsetX = 0.2f)))
        assertEquals(2L, hit(TouchCalibration(sigmaX = 0.4f)))
        assertEquals(1L, hit(TouchCalibration(offsetX = Float.NaN)))
        assertEquals(1L, hit(TouchCalibration(sigmaX = 0f)))
    }

    @Test
    fun `extreme calibration cannot bypass cap uniform fallback or empty prior`() {
        val models = mapOf('b' to TouchCalibration(-0.55f, 0f, 0.4f, 0.4f))
        for (x in listOf(0f, 25f, 50f, 74.99f, 75f)) {
            assertEquals(1L, PredictiveHitTest.resolve(x, 50f, listOf(a, b), mapOf('b' to 1f), models))
        }
        assertEquals(1L, PredictiveHitTest.resolve(99f, 50f, listOf(a, b), emptyMap(), models))
        assertEquals(1L, PredictiveHitTest.resolve(99f, 50f, listOf(a, b), mapOf('a' to 0.5f, 'b' to 0.5f), models))
    }

    @Test
    fun `duplicate codes retain instance ids and invalid geometry disables adjustment`() {
        assertEquals(7L, resolve(99f, 50f, listOf(a, b.copy(id = 7)), strongB))
        assertEquals(1L, resolve(99f, 50f, listOf(a, b.copy(code = 'a')), mapOf('a' to 1f)))
        assertEquals(1L, resolve(99f, 50f, listOf(a, b, c.copy(right = Float.NaN)), strongB))
    }

    @Test
    fun `enumerated grid creates no holes no gap fills and no nonadjacent jumps`() {
        val barrier = TouchKey(9, null, 200f, 0f, 220f, 200f)
        val keys = listOf(a, b, c, d, barrier, TouchKey(8, 'e', 225f, 0f, 300f, 200f))
        val distributions = listOf(strongB, mapOf('c' to 1f), mapOf('e' to 1f), mapOf('a' to 0.1f, 'b' to 0.45f, 'c' to 0.45f))
        for (weights in distributions) {
            for (ix in -2..602) for (iy in -2..402) {
                val x = ix / 2f
                val y = iy / 2f
                val original = baseline(x, y, keys)
                val resolved = resolve(x, y, keys, weights)
                if (original == null || original == barrier.id) assertEquals(original, resolved)
                else {
                    val from = keys.first { it.id == original }
                    val to = keys.first { it.id == resolved }
                    if (from.id != to.id) {
                        val sharesVerticalEdge = (from.right == to.left || from.left == to.right) &&
                            y >= maxOf(from.top, to.top) && y < minOf(from.bottom, to.bottom)
                        val sharesHorizontalEdge = (from.bottom == to.top || from.top == to.bottom) &&
                            x >= maxOf(from.left, to.left) && x < minOf(from.right, to.right)
                        assertEquals(true, sharesVerticalEdge || sharesHorizontalEdge)
                    }
                }
            }
        }
    }

    private fun assertBaselineGrid(keys: List<TouchKey>, weights: Map<Char, Float>) {
        for (ix in -1..402) for (iy in -1..402) {
            val x = ix / 2f
            val y = iy / 2f
            assertEquals(baseline(x, y, keys), resolve(x, y, keys, weights))
        }
    }

    private fun baseline(x: Float, y: Float, keys: List<TouchKey>): Long? =
        keys.firstOrNull { x >= it.left && x < it.right && y >= it.top && y < it.bottom }?.id

    private fun resolve(x: Float, y: Float, keys: List<TouchKey>, weights: Map<Char, Float> = emptyMap()): Long? =
        PredictiveHitTest.resolve(x, y, keys, weights)
}
