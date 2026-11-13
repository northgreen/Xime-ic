package com.kingzcheung.xime.settings

import java.io.File
import java.io.RandomAccessFile

/** 浏览只持有当前页，搜索匹配数与整库数量独立于页内列表。 */
data class UserDictPage(
    val entries: List<DictEntry>,
    val totalEntries: Int,
    val matchingEntries: Int,
    val pageIndex: Int,
    val pageSize: Int,
) {
    val hasNext: Boolean get() = (pageIndex.toLong() + 1) * pageSize < matchingEntries
}

/** 独立核对原生写出的快照，拒绝磁盘不足造成的少行或半行。 */
internal fun userDictSnapshotIsComplete(file: File, expected: Int, checkpoint: () -> Unit = {}): Boolean {
    val page = readUserDictPage(file, "", 0, checkpoint = checkpoint)
    val complete = RandomAccessFile(file, "r").use {
        if (it.length() == 0L) expected == 0 else { it.seek(it.length() - 1); it.read() == 10 }
    }
    return page.totalEntries == expected && complete
}

/** 逐行扫描磁盘快照，不构建整库文本或匹配列表；checkpoint允许后台任务及时取消。 */
internal fun readUserDictPage(
    file: File,
    query: String,
    pageIndex: Int,
    pageSize: Int = 200,
    checkpoint: () -> Unit = {},
): UserDictPage {
    require(pageIndex >= 0)
    require(pageSize in 1..200)
    val start = pageIndex.toLong() * pageSize
    val entries = ArrayList<DictEntry>(pageSize)
    var total = 0
    var matching = 0
    file.bufferedReader(Charsets.UTF_8).use { reader ->
        reader.forEachUserDictLine { raw ->
            checkpoint()
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith('#')) return@forEachUserDictLine
            val firstTab = line.indexOf('\t')
            if (firstTab < 0) return@forEachUserDictLine
            val secondTab = line.indexOf('\t', firstTab + 1)
            val word = line.substring(0, firstTab)
            val code = if (secondTab < 0) line.substring(firstTab + 1) else line.substring(firstTab + 1, secondTab)
            total++
            if (query.isNotEmpty() && !word.contains(query) && !code.contains(query, ignoreCase = true)) return@forEachUserDictLine
            if (matching.toLong() >= start && entries.size < pageSize) {
                val weight = if (secondTab < 0) null else line.substring(secondTab + 1).substringBefore('\t').toIntOrNull()
                entries.add(DictEntry(word, code, weight))
            }
            matching++
        }
    }
    return UserDictPage(entries, total, matching, pageIndex, pageSize)
}
