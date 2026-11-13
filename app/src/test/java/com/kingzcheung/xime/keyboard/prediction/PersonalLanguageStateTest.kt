package com.kingzcheung.xime.keyboard.prediction

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class PersonalLanguageStateTest {
    private val entry = PersonalNextKeyModel.Entry("pinyin_simp", false, "nihao", 12, 23)

    @Test fun `bounded versioned state round trips without loss`() {
        val entries = listOf(entry, entry.copy(ascii = true, code = "hello"))
        assertEquals(entries, PersonalLanguageState.read(ByteArrayInputStream(PersonalLanguageState.encode(entries))))
    }

    @Test fun `empty state is valid`() {
        assertTrue(PersonalLanguageState.decode("{\"version\":1,\"entries\":[]}").isEmpty())
    }

    @Test fun `malformed unsupported and duplicate objects are rejected`() {
        val valid = PersonalLanguageState.encode(listOf(entry)).toString(Charsets.UTF_8)
        for (invalid in listOf(
            "{", "[]", valid.replace("\"version\":1", "\"version\":2"),
            valid.replace("\"version\":1", "\"version\":1,\"version\":1"),
            valid.replace("\"schema\":", "\"schema\":\"pinyin_simp\",\"schema\":"),
            valid.replace("\"schema\":", "\"schema\":\"pinyin_simp\",\"schem\\u0061\":"),
            valid.replace("\"count\":12", "\"count\":-1"),
            valid.replace("\"count\":12", "\"count\":1.5"),
            valid.replace("\"count\":12", "\"count\":\"12\""),
            valid.replace("\"ascii\":false", "\"ascii\":\"false\""),
            valid.replace("nihao", "ni3hao"), valid.replace("pinyin_simp", "unsupported"),
            valid.replace("\"version\":1", "\"version\":1,\"unknown\":0"),
        )) rejected { PersonalLanguageState.decode(invalid) }
    }

    @Test fun `duplicate entries and excessive entry counts are rejected`() {
        rejected { PersonalLanguageState.encode(listOf(entry, entry)) }
        rejected { PersonalLanguageState.encode(List(PersonalLanguageState.MAX_ENTRIES + 1) { entry }) }
    }

    @Test fun `oversized bytes and malformed utf8 are rejected before model load`() {
        rejected { PersonalLanguageState.read(ByteArrayInputStream(ByteArray(PersonalLanguageState.MAX_BYTES + 1) { ' '.code.toByte() })) }
        rejected { PersonalLanguageState.read(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28))) }
        rejected { PersonalLanguageState.decode("{\"version\":1,\"entries\":[[[[]]]]}") }
    }

    private fun rejected(action: () -> Unit) {
        var rejected = false
        try { action() } catch (_: Exception) { rejected = true }
        assertTrue("Expected invalid personal prediction state to be rejected", rejected)
    }
}
