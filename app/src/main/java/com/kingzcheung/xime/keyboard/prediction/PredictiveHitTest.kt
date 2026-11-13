package com.kingzcheung.xime.keyboard.prediction

import kotlin.math.max
import kotlin.math.min
import kotlin.math.ln

data class TouchKey(
    val id: Long,
    val code: Char?,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

object PredictiveHitTest {
    // 实验性保守门槛，不宣称这些权重已经过真实输入校准。
    private const val MIN_PEAK = 0.4
    private const val MIN_SPREAD = 0.1
    private const val MAX_MOVEMENT = 0.25
    private val DEFAULT_CALIBRATION = TouchCalibration()
    private val MIN_SCORE_GAIN = ln(1.5)

    fun resolve(
        x: Float,
        y: Float,
        keys: List<TouchKey>,
        probabilities: Map<Char, Float>,
        calibrations: Map<Char, TouchCalibration> = emptyMap(),
    ): Long? {
        val baseline = keys.firstOrNull { it.contains(x, y) } ?: return null
        if (!baseline.code.isLetterCode() || keys.any { !it.hasValidBounds() }) return baseline.id
        val weights = usableWeights(probabilities) ?: return baseline.id
        return resolveWeighted(x, y, baseline, keys, weights, calibrations)
    }

    /** 批量可视化只归一化一次，裁决规则与单次触摸共用。 */
    fun prepare(
        keys: List<TouchKey>,
        probabilities: Map<Char, Float>,
        calibrations: Map<Char, TouchCalibration> = emptyMap(),
    ): (Float, Float) -> Long? {
        val weights = if (keys.all { it.hasValidBounds() }) usableWeights(probabilities) else null
        return { x, y ->
            val baseline = keys.firstOrNull { it.contains(x, y) }
            when {
                baseline == null -> null
                weights == null || !baseline.code.isLetterCode() -> baseline.id
                else -> resolveWeighted(x, y, baseline, keys, weights, calibrations)
            }
        }
    }

    private fun resolveWeighted(
        x: Float, y: Float, baseline: TouchKey, keys: List<TouchKey>,
        weights: Map<Char, Double>, calibrations: Map<Char, TouchCalibration>,
    ): Long {
        val baselineScore = score(x, y, baseline, weights, calibrations)
        var winner = baseline.id
        var bestGain = MIN_SCORE_GAIN
        for (candidate in keys) {
            if (candidate === baseline || !candidate.code.isLetterCode()) continue
            if ((weights[candidate.code] ?: 0.0) <= 0.0) continue
            val crossing = crossing(x, y, baseline, candidate) ?: continue
            if (crossing.distance >= crossing.limit) continue
            if (keys.any { it.code == null && it.blocks(x, y, crossing) }) continue
            // 空间与语言共同裁决；25%为独立硬上限，个人偏移也不能抢走键心。
            val gain = score(x, y, candidate, weights, calibrations) - baselineScore
            if (gain > bestGain) {
                bestGain = gain
                winner = candidate.id
            }
        }
        return winner
    }

    private fun score(
        x: Float,
        y: Float,
        key: TouchKey,
        weights: Map<Char, Double>,
        calibrations: Map<Char, TouchCalibration>,
    ): Double {
        val calibration = calibrations[key.code]?.takeIf { it.isValid() } ?: DEFAULT_CALIBRATION
        val dx = (x - key.left) / key.width() - 0.5 - calibration.offsetX
        val dy = (y - key.top) / key.height() - 0.5 - calibration.offsetY
        val sx = calibration.sigmaX.toDouble()
        val sy = calibration.sigmaY.toDouble()
        // 固定底噪避免“未列出的字母绝不可能”；分支权重并非校准过的真实概率。
        return ln((weights[key.code] ?: 0.0).coerceAtLeast(0.01)) -
            0.5 * (dx * dx / (sx * sx) + dy * dy / (sy * sy)) - ln(sx * sy)
    }

    private fun usableWeights(probabilities: Map<Char, Float>): Map<Char, Double>? {
        if (probabilities.isEmpty()) return null
        if (probabilities.any { (code, value) ->
                !code.isLetterCode() || !value.isFinite() || value < 0f || value > 1f
            }) return null
        val peak = probabilities.values.maxOrNull()!!.toDouble()
        if (peak < MIN_PEAK) return null
        val total = probabilities.values.sumOf { it.toDouble() }
        val weights = probabilities.mapValues { it.value / total }
        // 单候选可以确定方向；多个等权候选不能凭几何改变原命中。
        if (weights.size > 1 && weights.values.maxOrNull()!! - weights.values.minOrNull()!! < MIN_SPREAD) {
            return null
        }
        return weights
    }

    private data class Crossing(val distance: Double, val limit: Double, val x: Float, val y: Float)

    private fun crossing(x: Float, y: Float, base: TouchKey, candidate: TouchKey): Crossing? {
        val horizontalLimit = min(base.width(), candidate.width()) * MAX_MOVEMENT
        val verticalLimit = min(base.height(), candidate.height()) * MAX_MOVEMENT
        // 同一实际边界直接比较，避免 epsilon 把真实间隙误当邻接。
        return when {
            base.right == candidate.left && y.inOverlap(base.top, base.bottom, candidate.top, candidate.bottom) ->
                Crossing(base.right.toDouble() - x, horizontalLimit, base.right, y)
            base.left == candidate.right && y.inOverlap(base.top, base.bottom, candidate.top, candidate.bottom) ->
                Crossing(x.toDouble() - base.left, horizontalLimit, base.left, y)
            base.bottom == candidate.top && x.inOverlap(base.left, base.right, candidate.left, candidate.right) ->
                Crossing(base.bottom.toDouble() - y, verticalLimit, x, base.bottom)
            base.top == candidate.bottom && x.inOverlap(base.left, base.right, candidate.left, candidate.right) ->
                Crossing(y.toDouble() - base.top, verticalLimit, x, base.top)
            else -> null
        }
    }

    private fun TouchKey.blocks(x: Float, y: Float, crossing: Crossing): Boolean =
        left <= max(x, crossing.x) && right > min(x, crossing.x) &&
            top <= max(y, crossing.y) && bottom > min(y, crossing.y)

    private fun TouchKey.contains(x: Float, y: Float): Boolean =
        x >= left && x < right && y >= top && y < bottom

    private fun TouchKey.hasValidBounds(): Boolean =
        left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() && left < right && top < bottom

    private fun TouchKey.width(): Double = right.toDouble() - left
    private fun TouchKey.height(): Double = bottom.toDouble() - top
    private fun Char?.isLetterCode(): Boolean = this != null && (this in 'a'..'z' || this in 'A'..'Z')
    private fun Float.inOverlap(a0: Float, a1: Float, b0: Float, b1: Float): Boolean =
        this >= max(a0, b0) && this < min(a1, b1)
}
