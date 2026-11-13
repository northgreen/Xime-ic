package com.kingzcheung.xime.ui.keyboard

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import com.kingzcheung.xime.keyboard.prediction.PredictiveHitTest
import com.kingzcheung.xime.keyboard.prediction.PredictiveRegionSnapshot
import com.kingzcheung.xime.keyboard.prediction.RegionTransform
import com.kingzcheung.xime.keyboard.prediction.TouchKey
import com.kingzcheung.xime.keyboard.prediction.rasterizePredictiveRegions
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同一1080×800画布对照旧绘制算法和实际缓存绘制入口，不将后台生成冒充逐帧成本。 */
class PredictiveOverlayPerformanceDeviceTest {
    @Test fun cachedDrawAvoidsDensePerFrameHitTesting() {
        val keys = ('a'..'z').mapIndexed { index, code ->
            val x = (index % 10) * 108f
            val y = (index / 10) * 260f
            TouchKey(index.toLong(), code, x, y, x + 108f, y + 260f)
        }
        val weights = mapOf('g' to 1f)
        val palette = IntArray(26) { Color.hsv((it * 137.5f) % 360f, 0.7f, 0.9f, 0.22f).toArgb() }
        val raster = rasterizePredictiveRegions(PredictiveRegionSnapshot(keys, weights, emptyMap()), 1080, 800,
            RegionTransform(0f, 0f, 1f, 0f, 0f, 1f))
        val pixels = IntArray(raster.codes.size) { palette.getOrElse(raster.codes[it] - 'a'.code) { 0 } }
        val texture = Bitmap.createBitmap(pixels, raster.columns, raster.rows, Bitmap.Config.ARGB_8888).asImageBitmap()
        val target = Bitmap.createBitmap(1080, 800, Bitmap.Config.ARGB_8888).asImageBitmap()
        val scope = CanvasDrawScope()
        val canvas = Canvas(target)
        val codes = keys.associate { it.id to it.code }
        fun draw(cached: Boolean): Long {
            val start = System.nanoTime()
            scope.draw(Density(1f), LayoutDirection.Ltr, canvas, Size(1080f, 800f)) {
                if (cached) drawPredictiveTouchRegions(texture) else {
                    var y = 0f
                    while (y < size.height) {
                        var x = 0f
                        while (x < size.width) {
                            val code = codes[PredictiveHitTest.resolve(x + 4, y + 4, keys, weights)]
                            if (code != null) drawRect(Color(palette[code - 'a']), Offset(x, y), Size(8f, 8f))
                            x += 8f
                        }
                        y += 8f
                    }
                }
            }
            return System.nanoTime() - start
        }
        repeat(3) { draw(false); draw(true) }
        val before = LongArray(10) { draw(false) }.sorted()
        val after = LongArray(30) { draw(true) }.sorted()
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT,
                "Overlay draw 1080x800: old p50=${before[5]}ns p95=${before[9]}ns; cached p50=${after[15]}ns p95=${after[28]}ns\n")
        })
        assertTrue("Cached draw must remove dense-grid CPU cost: old=$before cached=$after", after[15] < before[5])
    }
}
