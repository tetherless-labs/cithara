package com.gesaracino.cithara.ui.components

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

/**
 * The app's five text sizes, in sp, as the Views side has them in res/values/typography.xml:
 * 28 Headline, 22 Title, 16 Body, 14 Secondary, 12 Label (the smallest allowed).
 *
 * Material3's own scale has 15 styles and sizes between 11 and 57 sp. Every Compose style is
 * mapped here to the nearest of the five, so compose screens follow the scale without naming sizes.
 */
object CitharaTextSizes {
    const val HEADLINE = 28
    const val TITLE = 22
    const val BODY = 16
    const val SECONDARY = 14
    const val LABEL = 12
}

private fun TextStyle.at(size: Int, lineHeight: Int): TextStyle =
    copy(fontSize = size.sp, lineHeight = lineHeight.sp)

val CitharaTypography: Typography = Typography().let { base ->
    base.copy(
        displayLarge = base.displayLarge.at(CitharaTextSizes.HEADLINE, 36),
        displayMedium = base.displayMedium.at(CitharaTextSizes.HEADLINE, 36),
        displaySmall = base.displaySmall.at(CitharaTextSizes.HEADLINE, 36),
        headlineLarge = base.headlineLarge.at(CitharaTextSizes.HEADLINE, 36),
        headlineMedium = base.headlineMedium.at(CitharaTextSizes.HEADLINE, 36),
        headlineSmall = base.headlineSmall.at(CitharaTextSizes.TITLE, 28),
        titleLarge = base.titleLarge.at(CitharaTextSizes.TITLE, 28),
        titleMedium = base.titleMedium.at(CitharaTextSizes.BODY, 24),
        titleSmall = base.titleSmall.at(CitharaTextSizes.SECONDARY, 20),
        bodyLarge = base.bodyLarge.at(CitharaTextSizes.BODY, 24),
        bodyMedium = base.bodyMedium.at(CitharaTextSizes.SECONDARY, 20),
        bodySmall = base.bodySmall.at(CitharaTextSizes.LABEL, 16),
        labelLarge = base.labelLarge.at(CitharaTextSizes.SECONDARY, 20),
        labelMedium = base.labelMedium.at(CitharaTextSizes.LABEL, 16),
        labelSmall = base.labelSmall.at(CitharaTextSizes.LABEL, 16),
    )
}
