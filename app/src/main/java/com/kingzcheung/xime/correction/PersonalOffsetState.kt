package com.kingzcheung.xime.correction

import java.util.Collections
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class PersonalOffsetState(
    val global: Pair<Float, Float>? = null,
    val keys: Map<Char, Pair<Float, Float>> = emptyMap(),
    val sigmaX: Float? = null,
    val sigmaY: Float? = null,
)

internal fun parsePersonalOffsetState(
    text: String?, report: (String) -> Unit = {},
): PersonalOffsetState {
    if (text == null) {
        report("missing")
        return PersonalOffsetState()
    }
    val root = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: run {
        report("malformed")
        return PersonalOffsetState()
    }
    val keys = mutableMapOf<Char, Pair<Float, Float>>()
    (root["keys"] as? JsonObject)?.forEach { (key, value) ->
        if (key.length == 1 && key[0] in 'a'..'z') {
            parseOffsetPair(value)?.let { keys[key[0]] = it }
                ?: report("invalid key offset")
        } else {
            report("invalid key name")
        }
    }
    if (root.containsKey("keys") && root["keys"] !is JsonObject) report("invalid keys")
    val sigma = root["sigma"] as? JsonArray
    val state = PersonalOffsetState(
        global = parseOffsetPair(root["global"]),
        keys = Collections.unmodifiableMap(keys),
        sigmaX = parseFiniteFloat(sigma?.getOrNull(0))?.takeIf { it in 0.15f..0.40f },
        sigmaY = parseFiniteFloat(sigma?.getOrNull(1))?.takeIf { it in 0.15f..0.40f },
    )
    if (root.containsKey("global") && state.global == null) report("invalid global offset")
    if (root.containsKey("sigma") && (state.sigmaX == null || state.sigmaY == null)) report("invalid sigma")
    report("loaded")
    return state
}

internal fun updatePersonalOffsetState(
    previous: PersonalOffsetState,
    windowsX: Array<out Collection<Float>>,
    windowsY: Array<out Collection<Float>>,
    minimumKey: Int = 30, minimumGlobal: Int = 300, minimumScale: Int = 400,
): PersonalOffsetState {
    val x = pooledTouchSamples(windowsX)
    val y = pooledTouchSamples(windowsY)
    val gx = touchMedian(x, minimumGlobal)
    val gy = touchMedian(y, minimumGlobal)
    val keys = previous.keys.toMutableMap()
    for (i in windowsX.indices) {
        if (windowsX[i].size < minimumKey) continue
        keys['a' + i] = touchMedian(windowsX[i].toFloatArray()) to touchMedian(windowsY[i].toFloatArray())
    }
    return PersonalOffsetState(
        global = if (gx.isFinite() && gy.isFinite()) gx to gy else previous.global,
        keys = Collections.unmodifiableMap(keys),
        sigmaX = touchRobustScale(x, minimumScale).takeIf { it in 0.15f..0.40f } ?: previous.sigmaX,
        sigmaY = touchRobustScale(y, minimumScale).takeIf { it in 0.15f..0.40f } ?: previous.sigmaY,
    )
}

internal fun encodePersonalOffsetState(state: PersonalOffsetState, totalTaps: Int, unit: String): String =
    buildJsonObject {
        put("unit", unit)
        put("n_taps", totalTaps)
        state.global?.let { (x, y) -> put("global", offsetArray(x, y)) }
        put("keys", buildJsonObject {
            state.keys.forEach { (key, offset) -> put(key.toString(), offsetArray(offset.first, offset.second)) }
        })
        if (state.sigmaX != null || state.sigmaY != null) {
            put("sigma", buildJsonArray {
                add(state.sigmaX?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
                add(state.sigmaY?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)
            })
        }
    }.toString()

private fun offsetArray(x: Float, y: Float): JsonArray = buildJsonArray {
    add(JsonPrimitive(Math.round(x * 10000.0) / 10000.0))
    add(JsonPrimitive(Math.round(y * 10000.0) / 10000.0))
}

private fun parseOffsetPair(value: JsonElement?): Pair<Float, Float>? {
    val array = value as? JsonArray ?: return null
    val x = parseFiniteFloat(array.getOrNull(0)) ?: return null
    val y = parseFiniteFloat(array.getOrNull(1)) ?: return null
    if (abs(x) > 0.55f || abs(y) > 0.55f) return null
    return x to y
}

private fun parseFiniteFloat(value: JsonElement?): Float? =
    (value as? JsonPrimitive)?.floatOrNull?.takeIf { it.isFinite() }
