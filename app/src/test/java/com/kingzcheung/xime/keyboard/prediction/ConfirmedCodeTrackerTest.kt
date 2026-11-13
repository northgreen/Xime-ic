package com.kingzcheung.xime.keyboard.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConfirmedCodeTrackerTest {
    private val english = ConfirmedCodeTracker.Context(1L, "pinyin_simp", true, 0L)
    private val chinese = english.copy(ascii = false)

    @Test
    fun `verified English ledger produces lowercase sample once`() {
        val tracker = ConfirmedCodeTracker()
        type(tracker, english, "CAT")
        assertEquals(ConfirmedCodeTracker.Sample(english, "cat"), tracker.confirm(english, "CAT", true, true))
        assertNull(tracker.confirm(english, "CAT", true, true))
    }

    @Test
    fun `Chinese snapshots remove ASCII apostrophes and spaces across entire code`() {
        val tracker = ConfirmedCodeTracker()
        letter(tracker, chinese, "", "N", 'N')
        letter(tracker, chinese, "N' ", "N' I", 'I')
        letter(tracker, chinese, "N'I ", "N' I H", 'H')
        assertEquals(ConfirmedCodeTracker.Sample(chinese, "nih"), tracker.confirm(chinese, "N' I H ", true, true))
    }

    @Test
    fun `untrusted or unaccepted letter poisons remaining token`() {
        for ((trusted, accepted) in listOf(false to true, true to false, false to false)) {
            val tracker = ConfirmedCodeTracker()
            letter(tracker, english, "", "a", 'a')
            tracker.onLetter(english, "a", "ab", 'b', trusted, accepted)
            letter(tracker, english, "ab", "abc", 'c')
            assertNull(tracker.confirm(english, "abc", true, true))
            type(tracker, english, "ok")
            assertEquals("ok", tracker.confirm(english, "ok", true, true)?.code)
        }
    }

    @Test
    fun `reassigned first letter cannot become clean midway`() {
        val tracker = ConfirmedCodeTracker()
        tracker.onLetter(english, "", "b", 'a', false, true)
        letter(tracker, english, "b", "bc", 'c')
        assertNull(tracker.confirm(english, "bc", true, true))
    }

    @Test
    fun `invalid engine increments poison entire round`() {
        for (after in listOf("a", "abb", "ac", "b", "ab!")) {
            val tracker = ConfirmedCodeTracker()
            letter(tracker, chinese, "", "a", 'a')
            letter(tracker, chinese, "a", after, 'b')
            letter(tracker, chinese, after, after + "c", 'c')
            assertNull(tracker.confirm(chinese, after + "c", true, true))
        }
    }

    @Test
    fun `nonempty initial before cannot start learning`() {
        val tracker = ConfirmedCodeTracker()
        letter(tracker, english, "a", "ab", 'b')
        letter(tracker, english, "ab", "abc", 'c')
        assertNull(tracker.confirm(english, "abc", true, true))
    }

    @Test
    fun `mismatched before cannot repair itself on next letter`() {
        val tracker = ConfirmedCodeTracker()
        type(tracker, english, "ab")
        letter(tracker, english, "x", "xy", 'y')
        letter(tracker, english, "xy", "xyz", 'z')
        assertNull(tracker.confirm(english, "xyz", true, true))
    }

    @Test
    fun `partial commit discards round and rejects remaining suffix`() {
        val tracker = ConfirmedCodeTracker()
        type(tracker, chinese, "nihao")
        assertNull(tracker.confirm(chinese, "nihao", false, true))
        letter(tracker, chinese, "hao", "haom", 'm')
        assertNull(tracker.confirm(chinese, "haom", true, true))
        type(tracker, chinese, "ma")
        assertEquals("ma", tracker.confirm(chinese, "ma", true, true)?.code)
    }

    @Test
    fun `failed verification or mismatched confirmation consumes the round`() {
        for ((before, verified) in listOf("ab" to false, "a" to true, "" to true, "ab!" to true)) {
            val tracker = ConfirmedCodeTracker()
            type(tracker, english, "ab")
            assertNull(tracker.confirm(english, before, true, verified))
            assertNull(tracker.confirm(english, "ab", true, true))
        }
    }

    @Test
    fun `delete invalidation rejects residual code until genuinely empty before`() {
        val tracker = ConfirmedCodeTracker()
        type(tracker, chinese, "abcd")
        tracker.invalidate()
        letter(tracker, chinese, "ab", "abc", 'c')
        letter(tracker, chinese, "abc", "abcd", 'd')
        assertNull(tracker.confirm(chinese, "abcd", true, true))
        tracker.invalidate()
        type(tracker, chinese, "x")
        assertEquals("x", tracker.confirm(chinese, "x", true, true)?.code)
    }

    @Test
    fun `separator-only Chinese before is not a new token boundary`() {
        val tracker = ConfirmedCodeTracker()
        tracker.invalidate()
        letter(tracker, chinese, "' ", "' a", 'a')
        assertNull(tracker.confirm(chinese, "a", true, true))
    }

    @Test
    fun `each context component isolates letters and confirmations`() {
        for (changed in changedContexts()) {
            val tracker = ConfirmedCodeTracker()
            type(tracker, english, "ab")
            letter(tracker, changed, "ab", "abc", 'c')
            assertNull(tracker.confirm(changed, "abc", true, true))
            type(tracker, changed, "ok")
            assertEquals(ConfirmedCodeTracker.Sample(changed, "ok"), tracker.confirm(changed, "ok", true, true))
        }
    }

    @Test
    fun `asynchronous stale confirmation cannot revive or confirm a new context`() {
        for (changed in changedContexts()) {
            val tracker = ConfirmedCodeTracker()
            type(tracker, english, "old")
            type(tracker, changed, "new")
            assertNull(tracker.confirm(english, "old", true, true))
            assertNull(tracker.confirm(changed, "new", true, true))
        }
    }

    @Test
    fun `different context on confirmation clears even otherwise matching code`() {
        for (changed in changedContexts()) {
            val tracker = ConfirmedCodeTracker()
            type(tracker, english, "ab")
            assertNull(tracker.confirm(changed, "ab", true, true))
            assertNull(tracker.confirm(english, "ab", true, true))
        }
    }

    @Test
    fun `empty and invalid schemas do not produce samples`() {
        for (schema in listOf("", " ", "\n", "bad\u0000schema", "s".repeat(129))) {
            val tracker = ConfirmedCodeTracker()
            val context = english.copy(schema = schema)
            type(tracker, context, "a")
            assertNull(tracker.confirm(context, "a", true, true))
        }
    }

    @Test
    fun `canonical lengths one and 128 are accepted but empty and 129 are not`() {
        for (context in listOf(english, chinese)) {
            for (length in listOf(0, 1, 128, 129)) {
                val tracker = ConfirmedCodeTracker()
                val code = "A".repeat(length)
                type(tracker, context, code)
                val sample = tracker.confirm(context, code, true, true)
                if (length in 1..128) assertEquals(code.lowercase(), sample?.code) else assertNull(sample)
            }
        }
    }

    @Test
    fun `Chinese separator overhead does not count toward canonical length`() {
        val tracker = ConfirmedCodeTracker()
        var before = ""
        repeat(128) {
            val after = before + "A' "
            letter(tracker, chinese, before, after, 'A')
            before = after
        }
        assertEquals("a".repeat(128), tracker.confirm(chinese, before, true, true)?.code)
    }

    @Test
    fun `symbols non ASCII letters and English separators are rejected`() {
        for (context in listOf(english, chinese)) {
            for (invalid in listOf('!', '1', 'é', '中', '\t', '’', '\n', ' ', '\'')) {
                val tracker = ConfirmedCodeTracker()
                letter(tracker, context, "", invalid.toString(), invalid)
                letter(tracker, context, invalid.toString(), invalid + "a", 'a')
                assertNull(tracker.confirm(context, invalid + "a", true, true))
            }
        }
    }

    @Test
    fun `accepted event with empty after cannot yield a sample`() {
        val tracker = ConfirmedCodeTracker()
        letter(tracker, english, "", "", 'a')
        assertNull(tracker.confirm(english, "", true, true))
    }

    @Test
    fun `fresh empty before resets a dirty round without explicit confirmation`() {
        val tracker = ConfirmedCodeTracker()
        tracker.onLetter(english, "", "a", 'a', false, true)
        type(tracker, english, "fresh")
        assertEquals("fresh", tracker.confirm(english, "fresh", true, true)?.code)
    }

    private fun changedContexts() = listOf(
        english.copy(session = 2L), english.copy(schema = "other"),
        english.copy(ascii = false), english.copy(generation = 1L)
    )

    private fun type(tracker: ConfirmedCodeTracker, context: ConfirmedCodeTracker.Context, code: String) {
        var before = ""
        for (char in code) {
            letter(tracker, context, before, before + char, char)
            before += char
        }
    }

    private fun letter(tracker: ConfirmedCodeTracker, context: ConfirmedCodeTracker.Context, before: String, after: String, char: Char) {
        tracker.onLetter(context, before, after, char, trusted = true, accepted = true)
    }
}
