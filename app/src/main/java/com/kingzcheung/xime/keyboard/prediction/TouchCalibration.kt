package com.kingzcheung.xime.keyboard.prediction

/** 偏移和标准差均以键宽/键高为单位；跨分辨率复用个人触摸中心。 */
data class TouchCalibration(
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val sigmaX: Float = 0.25f,
    val sigmaY: Float = 0.25f,
) {
    fun isValid(): Boolean = offsetX.isFinite() && offsetY.isFinite() &&
        kotlin.math.abs(offsetX) <= 0.55f && kotlin.math.abs(offsetY) <= 0.55f &&
        sigmaX in 0.15f..0.40f && sigmaY in 0.15f..0.40f
}
