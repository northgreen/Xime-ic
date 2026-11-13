package com.kingzcheung.xime.keyboard.prediction

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PredictiveRegionRasterTest {
    private val keys = listOf(TouchKey(1, 'a', 0f, 0f, 100f, 100f), TouchKey(2, 'b', 100f, 0f, 200f, 100f))
    private val identity = RegionTransform(0f, 0f, 1f, 0f, 0f, 1f)

    @Test fun `every raster sample equals actual hit testing for default personal and fallback priors`() {
        for (weights in listOf(emptyMap(), mapOf('a' to 0.5f, 'b' to 0.5f), mapOf('b' to 1f), mapOf('b' to Float.NaN))) {
            for (calibration in listOf(emptyMap(), mapOf('b' to TouchCalibration(-0.2f, 0.1f, 0.2f, 0.3f)))) {
                val snapshot = PredictiveRegionSnapshot(keys, weights, calibration)
                val raster = rasterizePredictiveRegions(snapshot, 208, 104, identity)
                for (row in 0 until raster.rows) for (column in 0 until raster.columns) {
                    val id = PredictiveHitTest.resolve(column * 8f + 4, row * 8f + 4, keys, weights, calibration)
                    assertEquals(keys.firstOrNull { it.id == id }?.code?.code ?: 0, raster.codes[row * raster.columns + column])
                }
            }
        }
    }

    @Test fun `root translation and floating scaling preserve local raster`() {
        val weights = mapOf('b' to 1f)
        val original = rasterizePredictiveRegions(PredictiveRegionSnapshot(keys, weights, emptyMap()), 200, 100, identity)
        val transformed = keys.map { it.copy(left = 30 + it.left * 0.75f, right = 30 + it.right * 0.75f,
            top = 20 + it.top * 0.75f, bottom = 20 + it.bottom * 0.75f) }
        val scaled = rasterizePredictiveRegions(PredictiveRegionSnapshot(transformed, weights, emptyMap()), 200, 100,
            RegionTransform(30f, 20f, 0.75f, 0f, 0f, 0.75f))
        assertArrayEquals(original.codes, scaled.codes)
    }

    @Test fun `superseded work is cancellable on every row`() {
        var checkpoints = 0
        try {
            rasterizePredictiveRegions(PredictiveRegionSnapshot(keys, mapOf('b' to 1f), emptyMap()), 1080, 800, identity) {
                if (++checkpoints == 3) throw CancellationException("superseded")
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) { assertEquals(3, checkpoints) }
    }

    @Test fun `blank and zero size geometry produce no phantom regions`() {
        val snapshot = PredictiveRegionSnapshot(emptyList(), mapOf('b' to 1f), emptyMap())
        assertTrue(rasterizePredictiveRegions(snapshot, 64, 64, identity).codes.all { it == 0 })
        assertEquals(0, rasterizePredictiveRegions(snapshot, 0, 0, identity).codes.size)
    }
}
