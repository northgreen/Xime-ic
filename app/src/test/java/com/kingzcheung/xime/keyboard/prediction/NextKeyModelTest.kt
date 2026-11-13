package com.kingzcheung.xime.keyboard.prediction

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NextKeyModelTest {
    @Test
    fun `English branches count distinct subtree words rather than input order`() {
        val words = listOf("car", "cart", "cat", "cab", "dog", "CAR", "cat")
        val model = NextKeyModel.fromWords(words.asSequence())
        val prediction = model.predict("ca")

        assertEquals(setOf('r', 't', 'b'), prediction.keys)
        assertEquals(0.5f, prediction.getValue('r'), 0.000001f)
        assertEquals(0.25f, prediction.getValue('t'), 0.000001f)
        assertEquals(0.25f, prediction.getValue('b'), 0.000001f)
        assertEquals(prediction, model.predict("CA"))
        assertEquals(prediction, NextKeyModel.fromWords(words.reversed().asSequence()).predict("ca"))
        assertNormalized(prediction)
    }

    @Test
    fun `bundled English word list produces normalized branch counts`() {
        val stream = checkNotNull(javaClass.getResourceAsStream("/english.txt"))
        val words = stream.bufferedReader().use { it.readLines() }
        val model = NextKeyModel.fromWords(words.asSequence().constrainOnce())
        val counts = words.map { it.trim().lowercase() }
            .filter { word -> word.length in 1..128 && word.all { it in 'a'..'z' } }
            .distinct().filter { it.startsWith("th") && it.length > 2 }
            .groupingBy { it[2] }.eachCount()
        val total = counts.values.sum().toFloat()
        val expected = counts.mapValues { it.value / total }
        assertEquals(expected, model.predict("th"))
        assertEquals(expected, model.predict("th"))
        assertNormalized(expected)
    }

    @Test
    fun `English terminal continues only when a longer word exists`() {
        val model = NextKeyModel.fromWords(sequenceOf("car", "cart", "dog"))
        assertEquals(mapOf('t' to 1f), model.predict("car"))
        assertTrue(model.predict("cart").isEmpty())
        assertTrue(model.predict("carx").isEmpty())
        assertTrue(model.predict("cartdog").isEmpty())
    }

    @Test
    fun `invalid dictionary entries do not create branches`() {
        val model = NextKeyModel.fromWords(sequenceOf(" cat ", "café", "c3", "can't", "", "c".repeat(129)))
        assertEquals(mapOf('a' to 1f), model.predict("c"))
        assertTrue(NextKeyModel.fromWords(emptySequence()).predict("a").isEmpty())
    }

    @Test
    fun `pinyin handles incomplete and concatenated syllables`() {
        val model = NextKeyModel.pinyin()
        assertEquals(mapOf('g' to 1f), model.predict("zhon"))
        assertTrue(model.predict("zhonggu").containsKey('o'))
        assertTrue(model.predict("zhongguo").containsKey('n'))
        assertNormalized(model.predict("zhonggu"))
    }

    @Test
    fun `xian retains long syllable and shorter ambiguous segmentations`() {
        val model = NextKeyModel.pinyin()
        val prediction = model.predict("xian")
        // xian -> xiang；xia+n -> nv，不能只保留最长或最后一个匹配。
        assertTrue(prediction.containsKey('g'))
        assertTrue(prediction.containsKey('v'))
        assertFalse(model.predict("xia'n").containsKey('g'))
        assertTrue(prediction.keys.containsAll(model.predict("xi'an").keys))
        assertTrue(prediction.keys.containsAll(model.predict("xia'n").keys))
        assertFalse(prediction == model.predict("xi'an"))
        assertNormalized(prediction)
    }

    @Test
    fun `explicit syllable boundaries allow full syllable successors`() {
        val model = NextKeyModel.pinyin()
        for (prefix in listOf("ni'hao", "ni hao", "NI'HAO", "ni'hao'", "ni hao ")) {
            val prediction = model.predict(prefix)
            assertTrue("$prefix -> n", prediction.containsKey('n'))
            assertTrue("$prefix -> z", prediction.containsKey('z'))
            assertFalse(prediction.containsKey('\''))
            assertNormalized(prediction)
        }
        assertEquals(model.predict("ni'hao"), model.predict("ni hao"))
        assertEquals(model.predict("ni'hao'"), model.predict("zhong'"))
        assertEquals(model.predict("ni'hao'zhon"), mapOf('g' to 1f))
    }

    @Test
    fun `invalid inputs and illegal boundaries have no prediction`() {
        val pinyin = NextKeyModel.pinyin()
        for (prefix in listOf("", "qz", "zhonq", "ni'qz", "'ni", " ni", "ni''hao", "ni  hao", "ni' hao", "zhon'")) {
            assertTrue(prefix, pinyin.predict(prefix).isEmpty())
        }
        val english = NextKeyModel.fromWords(sequenceOf("hello"))
        for (prefix in listOf("", "hé", "h1", "h!", "h\n", "中文", "h'", "h ", "🙂")) {
            assertTrue(prefix, english.predict(prefix).isEmpty())
            assertTrue(prefix, pinyin.predict(prefix).isEmpty())
        }
    }

    @Test(timeout = 2000)
    fun `long ambiguous inputs remain bounded and oversized input is rejected`() {
        val model = NextKeyModel.pinyin()
        assertNormalized(model.predict("a".repeat(128)))
        assertTrue(model.predict("a".repeat(129)).isEmpty())
        assertTrue(model.predict("ni".repeat(10000)).isEmpty())
        val english = NextKeyModel.fromWords(sequenceOf("a".repeat(128)))
        assertEquals(mapOf('a' to 1f), english.predict("a".repeat(127)))
        assertTrue(english.predict("a".repeat(129)).isEmpty())
    }

    @Test
    fun `repeated predictions are deterministic and returned maps do not mutate the model`() {
        val model = NextKeyModel.pinyin()
        val before = model.predict("xian")
        val copy = before.toMutableMap()
        copy.clear()
        repeat(20) { assertEquals(before, model.predict("xian")) }
    }

    private fun assertNormalized(prediction: Map<Char, Float>) {
        assertTrue(prediction.isNotEmpty())
        assertTrue(prediction.keys.all { it in 'a'..'z' })
        assertTrue(prediction.values.all { it.isFinite() && it >= 0f })
        assertEquals(1.0, prediction.values.sumOf { it.toDouble() }, 0.000001)
    }
}
