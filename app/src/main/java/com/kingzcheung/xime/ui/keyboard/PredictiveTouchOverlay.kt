package com.kingzcheung.xime.ui.keyboard

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import com.kingzcheung.xime.keyboard.prediction.PredictiveRegionSnapshot
import com.kingzcheung.xime.keyboard.prediction.RegionTransform
import com.kingzcheung.xime.keyboard.prediction.rasterizePredictiveRegions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

private data class RegionRenderInput(
    val snapshot: PredictiveRegionSnapshot,
    val size: IntSize,
    val transform: RegionTransform,
)

/** 主线程只快照布局；密集采样在后台，每次输入变化会取消过期计算。 */
@Composable
internal fun rememberPredictiveRegionImage(
    router: PredictiveTouchRouter?,
    enabled: Boolean,
    coordinates: LayoutCoordinates?,
): State<ImageBitmap?> {
    val image = remember(router, enabled, coordinates) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(router, enabled, coordinates) {
        if (!enabled || router == null || coordinates == null) return@LaunchedEffect
        snapshotFlow {
            val snapshot = router.regionSnapshot()
            if (!coordinates.isAttached) null else {
                val origin = coordinates.localToRoot(Offset.Zero)
                val x = coordinates.localToRoot(Offset(1f, 0f)) - origin
                val y = coordinates.localToRoot(Offset(0f, 1f)) - origin
                RegionRenderInput(snapshot, coordinates.size, RegionTransform(origin.x, origin.y, x.x, x.y, y.x, y.y))
            }
        }.collectLatest { input ->
            image.value = null
            if (input == null || input.size.width <= 0 || input.size.height <= 0 || input.snapshot.keys.isEmpty()) return@collectLatest
            image.value = withContext(Dispatchers.Default) {
                val raster = rasterizePredictiveRegions(input.snapshot, input.size.width, input.size.height, input.transform) {
                    coroutineContext.ensureActive()
                }
                val palette = IntArray(26) { letter -> Color.hsv((letter * 137.5f) % 360f, 0.7f, 0.9f, 0.22f).toArgb() }
                val pixels = IntArray(raster.codes.size) { palette.getOrElse(raster.codes[it] - 'a'.code) { 0 } }
                Bitmap.createBitmap(pixels, raster.columns, raster.rows, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
        }
    }
    return image
}

/** 气泡、高亮和动画重绘仅提交一张低分辨率纹理，不运行命中计算。 */
internal fun DrawScope.drawPredictiveTouchRegions(image: ImageBitmap?) {
    if (image == null) return
    clipRect {
        drawImage(image, dstSize = IntSize(image.width * 8, image.height * 8), filterQuality = FilterQuality.None)
    }
}
