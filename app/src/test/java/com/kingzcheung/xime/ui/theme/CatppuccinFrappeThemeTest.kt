package com.kingzcheung.xime.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.kingzcheung.xime.settings.XimeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatppuccinFrappeThemeTest {
    private fun theme() = javaClass.classLoader!!.getResourceAsStream("xime.yaml")!!.bufferedReader().use {
        Yaml(configuration = YamlConfiguration(strictMode = false))
            .decodeFromString(XimeConfig.serializer(), it.readText())
            .colorSchemes!!.getValue("catppuccin_frappe")
    }

    @Test
    fun `builtin frappe uses its palette in both modes`() {
        val entry = theme()
        assertEquals("Catppuccin Frappé", entry.name)
        assertEquals(0xBABBF1L, entry.primaryColor)
        assertEquals("solid", entry.keyboardBackground?.type)
        assertEquals(0x303446L, entry.keyboardBackground?.color)
        assertEquals(entry.keyboardBackground?.color, entry.keyboardBackground?.colorDark)
        assertEquals(0x414559L, entry.keyBgColor)
        assertEquals(entry.keyBgColor, entry.keyBgColorDark)
        assertEquals(0x51576DL, entry.specialKeyBgColor)
        assertEquals(entry.specialKeyBgColor, entry.specialKeyBgColorDark)
        assertEquals(0xC6D0F5L, entry.keyTextColor)
        assertEquals(entry.keyTextColor, entry.keyTextColorDark)
        assertEquals(entry.candidateTextColor, entry.candidateTextColorDark)
        assertEquals(0x303446L, entry.candidateSelectedTextColor)
        assertEquals(entry.candidateSelectedTextColor, entry.candidateSelectedTextColorDark)
        assertEquals(0xBABBF1L, entry.candidateSelectedBgColor)
        assertEquals(entry.candidateSelectedBgColor, entry.candidateSelectedBgColorDark)
    }

    @Test
    fun `key and candidate text stay legible with distinct function keys`() {
        val entry = theme()
        fun color(value: Long?) = Color(0xFF000000L or requireNotNull(value))
        val key = color(entry.keyBgColor)
        val text = color(entry.keyTextColor)
        val background = color(entry.keyboardBackground?.color)
        val special = color(entry.specialKeyBgColor)
        fun contrast(a: Color, b: Color): Float {
            val first = a.luminance()
            val second = b.luminance()
            return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
        }
        assertTrue(contrast(text, key) >= 4.5f)
        assertTrue(contrast(color(entry.candidateTextColor), background) >= 4.5f)
        assertTrue(contrast(color(entry.candidateSelectedTextColor), color(entry.candidateSelectedBgColor)) >= 4.5f)
        assertTrue(contrast(KeyboardThemes.getSpecialKeyTextColorForBackground(special, text), special) >= 4.5f)
        assertTrue(contrast(special, key) >= 1.3f)
    }
}
