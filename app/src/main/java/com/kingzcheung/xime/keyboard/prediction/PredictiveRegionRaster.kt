package com.kingzcheung.xime.keyboard.prediction

/** 只含不可变数值；后台计算不得访问Compose布局节点或路由器回调。 */
data class PredictiveRegionSnapshot(
    val keys: List<TouchKey>,
    val probabilities: Map<Char, Float>,
    val calibrations: Map<Char, TouchCalibration>,
)

data class RegionTransform(
    val originX: Float, val originY: Float,
    val axisXX: Float, val axisXY: Float,
    val axisYX: Float, val axisYY: Float,
)

/** 每个像素对应原覆盖层的8px采样格，0表示空白，其余为实际命中字母。 */
data class PredictiveRegionRaster(val columns: Int, val rows: Int, val codes: IntArray)

fun rasterizePredictiveRegions(
    snapshot: PredictiveRegionSnapshot,
    width: Int,
    height: Int,
    transform: RegionTransform,
    checkpoint: () -> Unit = {},
): PredictiveRegionRaster {
    require(width >= 0 && height >= 0)
    val columns = (width + 7) / 8
    val rows = (height + 7) / 8
    val codes = IntArray(columns * rows)
    val resolve = PredictiveHitTest.prepare(snapshot.keys, snapshot.probabilities, snapshot.calibrations)
    val letters = snapshot.keys.associate { it.id to it.code }
    for (row in 0 until rows) {
        checkpoint()
        val y = row * 8f + 4f
        for (column in 0 until columns) {
            val x = column * 8f + 4f
            val rootX = transform.originX + transform.axisXX * x + transform.axisYX * y
            val rootY = transform.originY + transform.axisXY * x + transform.axisYY * y
            codes[row * columns + column] = letters[resolve(rootX, rootY)]?.code ?: 0
        }
    }
    return PredictiveRegionRaster(columns, rows, codes)
}
