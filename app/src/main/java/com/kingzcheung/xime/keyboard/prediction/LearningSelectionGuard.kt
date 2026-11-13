package com.kingzcheung.xime.keyboard.prediction

/** 学习只接受精确自身写入轨迹；不复用输出链路的时间容错。由Main线程使用。 */
class LearningSelectionGuard {
    var start: Int = -1; private set
    var end: Int = -1; private set
    private var composingStart = -1
    private val writes = ArrayDeque<Pair<Int, Int>>()
    val expectedCursor: Int get() = writes.lastOrNull()?.second ?: start

    fun reset(start: Int, end: Int) {
        this.start = start; this.end = end
        composingStart = -1
        writes.clear()
    }

    fun noteWrite(length: Int, composing: Boolean = false) {
        if (start < 0 || end < 0) return
        val from = expectedCursor
        val anchor = if (composingStart >= 0) composingStart else if (writes.isNotEmpty()) from else minOf(start, end)
        val target = anchor + length
        writes.addLast(from to target)
        if (writes.size > 128) writes.removeFirst()
        start = target; end = target
        composingStart = if (composing) anchor else -1
    }

    fun onSelection(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int, compositionStart: Int): Boolean {
        var trusted = newStart >= 0 && newStart == newEnd && oldStart == newStart && oldEnd == newEnd
        if (!trusted && oldStart == oldEnd && newStart == newEnd) {
            // 宿主可合并连续写入回调，但必须能沿已登记的精确位置轨迹抵达目标。
            var cursor = oldStart
            var consumed = 0
            var started = false
            for ((from, to) in writes) {
                consumed++
                if (!started && from != cursor) continue
                if (from != cursor) break
                started = true
                cursor = to
                if (cursor == newStart) {
                    repeat(consumed) { writes.removeFirst() }
                    trusted = true
                    break
                }
            }
        }
        if (!trusted) writes.clear()
        start = newStart; end = newEnd
        if (writes.isEmpty()) composingStart = compositionStart
        return trusted
    }
}
