package com.kingzcheung.xime.ui.settings

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsTypographyTest {
    @Test
    fun allSettingsStylesShrinkWithoutChangingOtherAttributes() {
        val original = Typography()
        val compact = original.compactSettingsTypography()
        styles(original).zip(styles(compact)).forEach { (before, after) ->
            assertEquals(before.fontSize.value * 0.88f, after.fontSize.value, 0.001f)
            assertEquals(before.lineHeight.value * 0.85f, after.lineHeight.value, 0.001f)
            assertEquals(before.copy(fontSize = after.fontSize, lineHeight = after.lineHeight), after)
        }
        assertEquals(Typography(), original)
    }

    @Test
    fun previewStyleRetainsUnscaledKeyboardTypography() {
        assertEquals(Typography().bodyLarge, SettingsPreviewTextStyle)
    }

    private fun styles(typography: Typography): List<TextStyle> = with(typography) {
        listOf(
            displayLarge, displayMedium, displaySmall,
            headlineLarge, headlineMedium, headlineSmall,
            titleLarge, titleMedium, titleSmall,
            bodyLarge, bodyMedium, bodySmall,
            labelLarge, labelMedium, labelSmall,
        )
    }
}
