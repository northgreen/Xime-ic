package com.kingzcheung.xime.correction

import kotlin.math.abs

/** Only retained samples belong in calibration estimates; lifetime counts are telemetry. */
internal fun pooledTouchSamples(windows: Array<out Collection<Float>>): FloatArray {
    val samples = FloatArray(windows.sumOf { it.size })
    var index = 0
    for (window in windows) for (value in window) samples[index++] = value
    return samples
}

internal fun touchMedian(values: FloatArray, minimumSamples: Int = 1): Float {
    if (values.isEmpty() || values.size < minimumSamples) return Float.NaN
    val sorted = values.sortedArray()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle]
    else (sorted[middle - 1] + sorted[middle]) / 2f
}

internal fun touchRobustScale(values: FloatArray, minimumSamples: Int): Float {
    if (values.isEmpty() || values.size < minimumSamples) return Float.NaN
    val median = touchMedian(values)
    return 1.4826f * touchMedian(FloatArray(values.size) { abs(values[it] - median) })
}
