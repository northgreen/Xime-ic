package com.kingzcheung.xime.keyboard.prediction

/** 确认上屏编码的近期启发式权重，不是真实概率；所有调用由 host 同步保护。 */
class PersonalNextKeyModel(private val maxEntries: Int = 2048) {
    data class Entry(val schema: String, val ascii: Boolean, val code: String, val count: Int, val lastUsed: Long)

    private data class Key(val schema: String, val ascii: Boolean, val code: String)
    private val learned = linkedMapOf<Key, Entry>()
    private var sequence = 0L
    private var observationsSinceDecay = 0

    init {
        require(maxEntries in 1..MAX_ENTRIES) { "maxEntries must be in 1..$MAX_ENTRIES" }
    }

    fun observe(schema: String, ascii: Boolean, code: String): Boolean {
        if (!validSchema(schema)) return false
        val normalized = normalizeCode(code, ascii) ?: return false
        val key = Key(schema, ascii, normalized)
        if (sequence == Long.MAX_VALUE) rebaseSequence()
        val count = ((learned[key]?.count ?: 0) + 1).coerceAtMost(MAX_COUNT)
        learned[key] = Entry(schema, ascii, normalized, count, ++sequence)
        trimToCapacity()
        if (++observationsSinceDecay == DECAY_INTERVAL) decay()
        return true
    }

    fun blend(schema: String, ascii: Boolean, prefix: String, base: Map<Char, Float>): Map<Char, Float> {
        if (!validSchema(schema)) return base
        val normalized = normalizeCode(prefix, ascii) ?: return base
        val candidates = learned.values.filter { it.schema == schema && it.ascii == ascii }
        val direct = DoubleArray(26)
        for (entry in candidates) {
            if (entry.code.length > normalized.length && entry.code.startsWith(normalized)) {
                direct[entry.code[normalized.length] - 'a'] += entry.count.toDouble()
            }
        }
        val counts = if (direct.sum() >= MIN_DIRECT_COUNT) direct else suffixCounts(candidates, normalized)
        if (counts.sum() == 0.0) return base
        return mix(counts, base)
    }

    fun entries(): List<Entry> = java.util.Collections.unmodifiableList(learned.values.sortedBy { it.lastUsed })

    fun restore(entries: List<Entry>) {
        clear()
        for (entry in entries) {
            if (!validSchema(entry.schema) || entry.count <= 0 || entry.lastUsed < 0) continue
            val code = normalizeCode(entry.code, entry.ascii) ?: continue
            val key = Key(entry.schema, entry.ascii, code)
            val normalized = entry.copy(code = code, count = entry.count.coerceAtMost(MAX_COUNT))
            val existing = learned[key]
            if (existing == null || normalized.lastUsed >= existing.lastUsed) learned[key] = normalized
            trimToCapacity()
        }
        sequence = learned.values.maxOfOrNull { it.lastUsed } ?: 0L
        // 持久化仅存词条；恢复后的衰减相位由保留计数重建，不承诺跨进程精确时钟。
        observationsSinceDecay = (learned.values.sumOf { it.count.toLong() } % DECAY_INTERVAL).toInt()
    }

    fun clear() {
        learned.clear()
        sequence = 0L
        observationsSinceDecay = 0
    }

    private fun suffixCounts(candidates: List<Entry>, prefix: String): DoubleArray {
        for (length in minOf(MAX_SUFFIX_LENGTH, prefix.length) downTo 1) {
            val suffix = prefix.takeLast(length)
            val counts = DoubleArray(26)
            for (entry in candidates) {
                // 单次确认的完整词条不应成为任意上下文的强转移证据。
                if (entry.count < MIN_SUFFIX_ENTRY_COUNT) continue
                for (index in 0 until entry.code.length - length) {
                    if (entry.code.regionMatches(index, suffix, 0, length)) {
                        counts[entry.code[index + length] - 'a'] += entry.count.toDouble()
                    }
                }
            }
            if (counts.sum() >= MIN_SUFFIX_COUNT) return counts
        }
        return DoubleArray(26)
    }

    private fun mix(counts: DoubleArray, base: Map<Char, Float>): Map<Char, Float> {
        val prior = DoubleArray(26)
        for ((letter, weight) in base) {
            if (letter in 'a'..'z' && weight.isFinite() && weight > 0f) prior[letter - 'a'] = weight.toDouble()
        }
        val priorTotal = prior.sum()
        // 空或不可用基础仍保留26字母伪计数，避免少量确认把权重推成100%。
        for (index in prior.indices) prior[index] = if (priorTotal > 0) prior[index] / priorTotal else 1.0 / 26
        val denominator = counts.sum() + BASE_STRENGTH
        return ('a'..'z').associateWith { letter ->
            val index = letter - 'a'
            ((counts[index] + BASE_STRENGTH * prior[index]) / denominator).toFloat()
        }.filterValues { it > 0f }
    }

    private fun trimToCapacity() {
        if (learned.size <= maxEntries) return
        val oldest = learned.minByOrNull { it.value.lastUsed } ?: return
        learned.remove(oldest.key)
    }

    private fun decay() {
        observationsSinceDecay = 0
        val iterator = learned.entries.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            val count = item.value.count / 2
            if (count == 0) iterator.remove() else item.setValue(item.value.copy(count = count))
        }
    }

    private fun rebaseSequence() {
        val ordered = learned.entries.sortedBy { it.value.lastUsed }
        for ((index, item) in ordered.withIndex()) item.setValue(item.value.copy(lastUsed = index + 1L))
        sequence = learned.size.toLong()
    }

    private fun validSchema(schema: String): Boolean =
        schema.length in 1..MAX_SCHEMA_LENGTH && schema.isNotBlank() && schema.none { it.isISOControl() }

    private fun normalizeCode(input: String, ascii: Boolean): String? {
        if (input.isEmpty() || input.length > MAX_CODE_LENGTH) return null
        val normalized = StringBuilder(input.length)
        for (letter in input) {
            when (letter) {
                in 'a'..'z' -> normalized.append(letter)
                in 'A'..'Z' -> normalized.append(letter.lowercaseChar())
                '\'', ' ' -> if (ascii) return null
                else -> return null
            }
        }
        return normalized.toString().takeIf { it.isNotEmpty() }
    }

    private companion object {
        const val MAX_ENTRIES = 2048
        const val MAX_SCHEMA_LENGTH = 128
        const val MAX_CODE_LENGTH = 128
        const val MAX_COUNT = 1_000_000
        const val DECAY_INTERVAL = 1024
        const val BASE_STRENGTH = 32.0
        const val MAX_SUFFIX_LENGTH = 3
        // 两次完整前缀确认即可使用；弱前缀回退到已至少重复确认两次的词内转移。
        const val MIN_DIRECT_COUNT = 2.0
        const val MIN_SUFFIX_ENTRY_COUNT = 2
        const val MIN_SUFFIX_COUNT = 2.0
    }
}
