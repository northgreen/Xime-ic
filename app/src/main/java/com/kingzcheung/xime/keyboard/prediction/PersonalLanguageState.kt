package com.kingzcheung.xime.keyboard.prediction

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Disk format boundary; no Android or native dependencies. */
internal object PersonalLanguageState {
    const val MAX_BYTES = 2 * 1024 * 1024
    const val MAX_ENTRIES = 2048
    private val entryKeys = setOf("schema", "ascii", "code", "count", "lastUsed")

    fun read(input: InputStream): List<PersonalNextKeyModel.Entry> {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - bytes.size()))
            if (size < 0) break
            bytes.write(buffer, 0, size)
            require(bytes.size() <= MAX_BYTES) { "Personal language file exceeds size limit" }
        }
        val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        return decode(text)
    }

    fun decode(text: String): List<PersonalNextKeyModel.Entry> {
        require(text.length <= MAX_BYTES && text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) {
            "Personal language file exceeds size limit"
        }
        checkNesting(text)
        val root = Json.parseToJsonElement(text) as? JsonObject
            ?: error("Personal language root must be an object")
        require(root.keys == setOf("version", "entries")) { "Unexpected personal language fields" }
        require(integer(root["version"]?.jsonPrimitive) == 1L) { "Unsupported personal language version" }
        val entries = root["entries"] as? JsonArray ?: error("Entries must be an array")
        require(entries.size <= MAX_ENTRIES) { "Too many personal language entries" }
        val parsed = entries.map { parseEntry(it as? JsonObject ?: error("Entry must be an object")) }
        require(parsed.map { Triple(it.schema, it.ascii, it.code) }.toSet().size == parsed.size) {
            "Duplicate personal language entry"
        }
        return parsed
    }

    fun encode(entries: List<PersonalNextKeyModel.Entry>): ByteArray {
        require(entries.size <= MAX_ENTRIES) { "Too many personal language entries" }
        val root = buildJsonObject {
            put("version", 1)
            put("entries", JsonArray(entries.map { entry ->
                buildJsonObject {
                    put("schema", entry.schema)
                    put("ascii", entry.ascii)
                    put("code", entry.code)
                    put("count", entry.count)
                    put("lastUsed", entry.lastUsed)
                }
            }))
        }
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "Personal language file exceeds size limit" }
        decode(bytes.toString(Charsets.UTF_8))
        return bytes
    }

    private fun parseEntry(entry: JsonObject): PersonalNextKeyModel.Entry {
        require(entry.keys == entryKeys) { "Unexpected personal language entry fields" }
        val schema = string(entry["schema"] as? JsonPrimitive)
        val asciiValue = entry["ascii"] as? JsonPrimitive ?: error("ASCII must be a boolean")
        require(!asciiValue.isString && asciiValue.content in setOf("true", "false")) {
            "ASCII must be a boolean"
        }
        val ascii = asciiValue.content == "true"
        val code = string(entry["code"] as? JsonPrimitive)
        require(validMode(schema, ascii)) { "Invalid personal language schema or mode" }
        require(code.length in 1..128 && code.all { it in 'a'..'z' }) {
            "Invalid personal language code"
        }
        val count = integer(entry["count"] as? JsonPrimitive)
        val lastUsed = integer(entry["lastUsed"] as? JsonPrimitive)
        require(count in 1..1_000_000L) { "Invalid personal language count" }
        require(lastUsed >= 0) { "Invalid personal language timestamp" }
        return PersonalNextKeyModel.Entry(schema, ascii, code, count.toInt(), lastUsed)
    }

    private fun string(value: JsonPrimitive?): String {
        require(value != null && value.isString) { "Expected personal language string" }
        return value.content
    }

    fun validMode(schema: String, ascii: Boolean): Boolean =
        (ascii || schema == "pinyin_simp") && schema.length in 1..128 &&
            schema.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }

    private fun integer(value: JsonPrimitive?): Long {
        require(value != null && !value.isString && value.content.matches(Regex("0|[1-9][0-9]*"))) {
            "Expected personal language nonnegative integer"
        }
        return value.content.toLongOrNull() ?: error("Personal language integer overflow")
    }

    // Bound parser recursion before constructing a JSON tree, including adversarial unknown fields.
    private fun checkNesting(text: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        var stringStart = 0
        val objectKeys = ArrayDeque<MutableSet<String>>()
        for ((index, char) in text.withIndex()) {
            if (escaped) { escaped = false; continue }
            if (quoted && char == '\\') { escaped = true; continue }
            if (char == '"') {
                if (quoted) checkKey(text, stringStart, index, objectKeys.lastOrNull())
                else stringStart = index
                quoted = !quoted
                continue
            }
            if (quoted) continue
            if (char == '{' || char == '[') depth++
            require(depth <= 3) { "Personal language JSON is too deeply nested" }
            if (char == '{') objectKeys.addLast(mutableSetOf())
            if (char == '}') {
                require(objectKeys.isNotEmpty()) { "Unexpected personal language object end" }
                objectKeys.removeLast()
            }
            if (char == '}' || char == ']') depth--
        }
    }

    private fun checkKey(text: String, start: Int, end: Int, keys: MutableSet<String>?) {
        var next = end + 1
        while (next < text.length && text[next].isWhitespace()) next++
        if (next == text.length || text[next] != ':') return
        require(keys != null && end - start <= 64) { "Invalid personal language field name" }
        val key = Json.parseToJsonElement(text.substring(start, end + 1)).jsonPrimitive.content
        require(keys.add(key)) { "Duplicate personal language field" }
    }
}
