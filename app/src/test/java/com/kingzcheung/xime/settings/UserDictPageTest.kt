package com.kingzcheung.xime.settings

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CancellationException

class UserDictPageTest {
    @Test fun `truncated snapshot is rejected even if the last partial row looks parseable`() = dictionary(2) { file ->
        assertTrue(userDictSnapshotIsComplete(file, 2))
        assertFalse(userDictSnapshotIsComplete(file, 3))
        file.writeText("词\tci\t1\n词二\tci er")
        assertFalse(userDictSnapshotIsComplete(file, 2))
    }

    @Test fun `single unbroken oversized row is rejected without unbounded allocation`() = dictionary(0) { file ->
        file.writeText("a".repeat(MAX_USER_DICT_LINE_CHARS + 1))
        try {
            readUserDictPage(file, "", 0)
            fail("Oversized record must report an error")
        } catch (error: java.io.IOException) { assertTrue(error.message.orEmpty().contains("单条")) }
    }
    private fun dictionary(rows: Int, block: (File) -> Unit) {
        val file = File.createTempFile("userdict-page-", ".txt")
        try {
            file.bufferedWriter().use { out ->
                out.appendLine("# Rime user dictionary export")
                repeat(rows) { index -> out.appendLine("词$index\tCODE$index\t$index") }
            }
            block(file)
        } finally { file.delete() }
    }

    @Test fun `large dictionary keeps at most one page and counts all entries`() = dictionary(400_001) { file ->
        assertTrue(file.length() > 8 * 1024 * 1024)
        val first = readUserDictPage(file, "", 0)
        assertEquals(400_001, first.totalEntries)
        assertEquals(400_001, first.matchingEntries)
        assertEquals(200, first.entries.size)
        assertEquals("词0", first.entries.first().word)
        assertEquals("词199", first.entries.last().word)
        assertTrue(first.hasNext)
        val last = readUserDictPage(file, "", 2_000)
        assertEquals(1, last.entries.size)
        assertEquals("词400000", last.entries.single().word)
        assertEquals(400000, last.entries.single().weight)
        assertFalse(last.hasNext)
    }

    @Test fun `search scans beyond first page without retaining earlier matches`() = dictionary(1_000) { file ->
        val page = readUserDictPage(file, "code99", 0, 5)
        assertEquals(1_000, page.totalEntries)
        assertEquals(11, page.matchingEntries)
        assertEquals(listOf("词99", "词990", "词991", "词992", "词993"), page.entries.map { it.word })
        assertTrue(page.hasNext)
        val tail = readUserDictPage(file, "code99", 2, 5)
        assertEquals("词999", tail.entries.single().word)
        assertFalse(tail.hasNext)
        assertEquals(1, readUserDictPage(file, "词999", 0).matchingEntries)
        assertTrue(readUserDictPage(file, "absent", 0).entries.isEmpty())
    }

    @Test fun `empty file comments malformed lines and two column rows stay compatible`() = dictionary(0) { file ->
        assertEquals(0, readUserDictPage(file, "", 0).totalEntries)
        file.appendText("\n# comment\ninvalid\n词\tci\n词二\tci er\tbad\n")
        val page = readUserDictPage(file, "", 0)
        assertEquals(2, page.totalEntries)
        assertEquals(listOf(null, null), page.entries.map { it.weight })
    }

    @Test fun `scan supports prompt cancellation`() = dictionary(1_000) { file ->
        var visited = 0
        try {
            readUserDictPage(file, "", 0) {
                if (++visited == 10) throw CancellationException("superseded")
            }
            fail("must stop scanning")
        } catch (_: CancellationException) { assertEquals(10, visited) }
    }
}
