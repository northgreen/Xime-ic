package com.kingzcheung.xime.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle

internal val SettingsPreviewTextStyle = Typography().bodyLarge

internal fun Typography.compactSettingsTypography(): Typography {
    fun TextStyle.compact() = copy(fontSize = fontSize * 0.88f, lineHeight = lineHeight * 0.85f)
    return Typography(
        displayLarge = displayLarge.compact(),
        displayMedium = displayMedium.compact(),
        displaySmall = displaySmall.compact(),
        headlineLarge = headlineLarge.compact(),
        headlineMedium = headlineMedium.compact(),
        headlineSmall = headlineSmall.compact(),
        titleLarge = titleLarge.compact(),
        titleMedium = titleMedium.compact(),
        titleSmall = titleSmall.compact(),
        bodyLarge = bodyLarge.compact(),
        bodyMedium = bodyMedium.compact(),
        bodySmall = bodySmall.compact(),
        labelLarge = labelLarge.compact(),
        labelMedium = labelMedium.compact(),
        labelSmall = labelSmall.compact(),
    )
}

@Composable
internal fun SettingsTheme(content: @Composable () -> Unit) {
    val typography = MaterialTheme.typography
    val compact = remember(typography) { typography.compactSettingsTypography() }
    MaterialTheme(typography = compact, content = content)
}
