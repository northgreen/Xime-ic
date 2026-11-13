package com.kingzcheung.xime.keyboard.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalNextKeyModelTest {
    @Test fun `equal personal branches preserve equal prior fallback without zero letter padding`() {
        val model = PersonalNextKeyModel()
        repeat(4) { model.observe("pinyin_simp", true, "ha"); model.observe("pinyin_simp", true, "hb") }
        val weights = model.blend("pinyin_simp", true, "h", mapOf('a' to 0.5f, 'b' to 0.5f))
        assertEquals(mapOf('a' to 0.5f, 'b' to 0.5f), weights)
        val keys = listOf(TouchKey(1, 'a', 0f, 0f, 100f, 100f), TouchKey(2, 'b', 100f, 0f, 200f, 100f))
        assertEquals(1L, PredictiveHitTest.resolve(99f, 50f, keys, weights))
    }
    private val base = mapOf('a' to 0.25f, 'o' to 0.75f)

    @Test
    fun `cold start and absent statistics preserve the exact base`() {
        val model = PersonalNextKeyModel()
        assertSame(base, model.blend("pinyin", false, "h", base))
        assertTrue(model.blend("pinyin", false, "h", emptyMap()).isEmpty())
        model.observe("pinyin", false, "hao")
        assertSame(base, model.blend("pinyin", false, "h", base))
    }

    @Test
    fun `repeated confirmed codes raise target weight using strength 32`() {
        val model = PersonalNextKeyModel()
        repeat(2) { assertTrue(model.observe("pinyin", false, "hao")) }
        val initial = model.blend("pinyin", false, "h", base)
        assertEquals((2f + 32f * 0.25f) / 34f, initial.getValue('a'), 0.000001f)
        repeat(20) { model.observe("pinyin", false, "hao") }
        assertTrue(model.blend("pinyin", false, "h", base).getValue('a') > initial.getValue('a'))
        assertEquals(22, model.entries().single().count)
    }

    @Test
    fun `reliable complete prefix wins over more frequent suffix`() {
        val model = PersonalNextKeyModel()
        repeat(2) { model.observe("s", true, "abcx") }
        repeat(20) { model.observe("s", true, "zbcy") }
        val weights = model.blend("s", true, "abc", emptyMap())
        assertTrue(weights.getValue('x') > weights.getValue('y'))
        assertNormalized(weights)
    }

    @Test
    fun `longest available suffix wins and can fall back to one or two letters`() {
        val model = PersonalNextKeyModel()
        repeat(2) { model.observe("s", true, "zabcx") }
        repeat(20) { model.observe("s", true, "ubcy") }
        repeat(30) { model.observe("s", true, "vcz") }
        assertTarget(model, "qabc", 'x')
        assertTarget(model, "qbc", 'y')
        assertTarget(model, "qc", 'z')
    }

    @Test
    fun `weak complete prefix backs off without using single occurrence entries`() {
        val model = PersonalNextKeyModel()
        model.observe("s", true, "qabcx")
        repeat(2) { model.observe("s", true, "zabcy") }
        assertTarget(model, "qabc", 'y')
        model.clear()
        model.observe("s", true, "aaaaab")
        assertSame(base, model.blend("s", true, "qa", base))
    }

    @Test
    fun `suffix transitions include internal occurrences but never cross codes`() {
        val model = PersonalNextKeyModel()
        repeat(2) { model.observe("s", true, "ababx") }
        val weights = model.blend("s", true, "qab", emptyMap())
        assertEquals(weights.getValue('a'), weights.getValue('x'), 0f)
        assertTrue(weights.getValue('x') > weights.getValue('z'))
        model.clear()
        repeat(2) { model.observe("s", true, "abc") }
        repeat(2) { model.observe("s", true, "xyz") }
        assertSame(base, model.blend("s", true, "qc", base))
    }

    @Test
    fun `schema and ascii mode are independent namespaces`() {
        val model = PersonalNextKeyModel()
        repeat(3) { model.observe("s", false, "hao") }
        assertSame(base, model.blend("other", false, "h", base))
        assertSame(base, model.blend("s", true, "h", base))
        assertTrue(model.blend("s", false, "h", base) != base)
        model.observe("s", true, "hao")
        model.observe("other", false, "hao")
        assertEquals(3, model.entries().size)
    }

    @Test
    fun `ASCII case folds and Chinese ASCII separators are removed`() {
        val model = PersonalNextKeyModel()
        assertTrue(model.observe("s", false, "NI' HAO"))
        assertTrue(model.observe("s", false, "nihao"))
        assertEquals("nihao", model.entries().single().code)
        assertEquals(2, model.entries().single().count)
        assertEquals(model.blend("s", false, "ni", base), model.blend("s", false, "N'I ", base))
        assertTrue(model.observe("s", true, "CAT"))
        assertEquals("cat", model.entries().last().code)
    }

    @Test
    fun `invalid schema code and prefix never alter state or base`() {
        val model = PersonalNextKeyModel()
        for (schema in listOf("", " ", "s\n", "s".repeat(129))) {
            assertFalse(model.observe(schema, false, "abc"))
            assertSame(base, model.blend(schema, false, "a", base))
        }
        for (ascii in listOf(false, true)) {
            for (code in listOf("", "' ", "中文", "café", "a1", "a\t", "a’b", "🙂", "a".repeat(129))) {
                assertFalse("$ascii $code", model.observe("s", ascii, code))
                assertSame(base, model.blend("s", ascii, code, base))
            }
        }
        for (code in listOf("a'b", "a b")) assertFalse(model.observe("s", true, code))
        assertTrue(model.entries().isEmpty())
        assertTrue(model.observe("s".repeat(128), true, "A".repeat(128)))
    }

    @Test
    fun `capacity is global LRU and queries do not refresh recency`() {
        val model = PersonalNextKeyModel(2)
        model.observe("a", true, "cat")
        model.observe("b", false, "dog")
        model.observe("a", true, "cat")
        val before = model.entries()
        model.blend("b", false, "d", base)
        assertEquals(before, model.entries())
        model.observe("c", false, "fox")
        assertEquals(listOf("cat", "fox"), model.entries().map { it.code })
    }

    @Test
    fun `every 1024 valid observations halves counts and removes zeros`() {
        val model = PersonalNextKeyModel()
        model.observe("s", true, "rare")
        repeat(1022) { model.observe("s", true, "common") }
        repeat(20) { assertFalse(model.observe("s", true, "bad1")) }
        assertEquals(2, model.entries().size)
        model.observe("s", true, "common")
        assertEquals("common", model.entries().single().code)
        assertEquals(511, model.entries().single().count)
        repeat(1024) { model.observe("s", true, "common") }
        assertEquals(767, model.entries().single().count)
    }

    @Test
    fun `restore round trips entries and weights without aliasing input or snapshots`() {
        val model = PersonalNextKeyModel()
        repeat(3) { model.observe("s", true, "cat") }
        model.observe("other", false, "ni hao")
        val snapshot = model.entries()
        val input = snapshot.toMutableList()
        val restored = PersonalNextKeyModel()
        restored.restore(input)
        input.clear()
        assertEquals(snapshot, restored.entries())
        assertEquals(model.blend("s", true, "c", base), restored.blend("s", true, "c", base))
        model.observe("s", true, "cat")
        assertEquals(3, snapshot.first().count)
        restored.observe("s", true, "cat")
        assertEquals(model.entries(), restored.entries())
    }

    @Test(expected = UnsupportedOperationException::class)
    fun `entry snapshot rejects mutable list operations`() {
        val model = PersonalNextKeyModel()
        model.observe("s", true, "cat")
        (model.entries() as MutableList<PersonalNextKeyModel.Entry>).clear()
    }

    @Test
    fun `restore sanitizes counts codes timestamps duplicates and keeps newest bounded state`() {
        val model = PersonalNextKeyModel(2)
        model.restore(listOf(
            entry("old", 1, 1), entry("CAT", Int.MAX_VALUE, 10), entry("cat", 2, 2),
            entry("dog", 3, 9), entry("bad1", 10, 100), entry("zero", 0, 100),
            entry("negative", -1, 100), entry("time", 1, -1), entry("ignored", 1, 100).copy(schema = ""),
        ))
        assertEquals(listOf("dog", "cat"), model.entries().map { it.code })
        val capped = model.entries().last().count
        assertTrue(capped in 1 until Int.MAX_VALUE)
        model.observe("s", true, "cat")
        assertEquals(capped, model.entries().last().count)
    }

    @Test
    fun `maximum restored timestamp is safely rebased on observe`() {
        val model = PersonalNextKeyModel(2)
        model.restore(listOf(entry("cat", 2, Long.MAX_VALUE), entry("dog", 2, 10)))
        model.observe("s", true, "fox")
        assertEquals(listOf("cat", "fox"), model.entries().map { it.code })
        assertTrue(model.entries().all { it.lastUsed > 0 })
    }

    @Test
    fun `clear resets state and decay phase`() {
        val model = PersonalNextKeyModel()
        repeat(1023) { model.observe("s", true, "cat") }
        model.clear()
        assertTrue(model.entries().isEmpty())
        assertSame(base, model.blend("s", true, "c", base))
        model.observe("s", true, "dog")
        assertEquals(entry("dog", 1, 1), model.entries().single())
        model.restore(emptyList())
        assertTrue(model.entries().isEmpty())
    }

    @Test
    fun `personal mixtures sanitize unusable base and always return finite normalized weights`() {
        val model = PersonalNextKeyModel()
        repeat(2) { model.observe("s", true, "cat") }
        val invalid = mapOf('a' to Float.NaN, 'b' to Float.POSITIVE_INFINITY, 'c' to -1f, '中' to 3f)
        for (prior in listOf(emptyMap(), invalid, mapOf('a' to Float.MAX_VALUE, 'b' to Float.MAX_VALUE), base)) {
            val weights = model.blend("s", true, "c", prior)
            assertNormalized(weights)
            assertTrue(weights.getValue('a') < 1f)
        }
        val uniform = model.blend("s", true, "c", emptyMap())
        assertEquals((2.0 + 32.0 / 26) / 34, uniform.getValue('a').toDouble(), 0.000001)
        assertSame(invalid, model.blend("s", true, "unknown", invalid))
    }

    @Test
    fun `large observation and restore streams never exceed global capacity`() {
        val model = PersonalNextKeyModel()
        repeat(4096) { index ->
            model.observe("s$index", true, "abc")
            assertTrue(model.entries().size <= 2048)
        }
        model.restore((0..4096).map { entry("abc", 2, it.toLong()).copy(schema = "s$it") })
        assertEquals(2048, model.entries().size)
        assertEquals(2049L, model.entries().first().lastUsed)
        assertNormalized(model.blend("s4096", true, "a", emptyMap()))
    }

    @Test
    fun `invalid capacities fail explicitly`() {
        for (capacity in listOf(-1, 0, 2049, Int.MAX_VALUE)) {
            try {
                PersonalNextKeyModel(capacity)
                throw AssertionError("accepted capacity $capacity")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.contains("maxEntries"))
            }
        }
    }

    private fun entry(code: String, count: Int, lastUsed: Long) =
        PersonalNextKeyModel.Entry("s", true, code, count, lastUsed)

    private fun assertTarget(model: PersonalNextKeyModel, prefix: String, target: Char) {
        val weights = model.blend("s", true, prefix, emptyMap())
        assertEquals(target, weights.maxByOrNull { it.value }!!.key)
        assertNormalized(weights)
    }

    private fun assertNormalized(weights: Map<Char, Float>) {
        assertTrue(weights.keys.all { it in 'a'..'z' })
        assertTrue(weights.values.all { it.isFinite() && it >= 0f })
        assertEquals(1.0, weights.values.sumOf { it.toDouble() }, 0.000001)
    }
}
