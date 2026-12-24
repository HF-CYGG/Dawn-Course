package com.dawncourse.core.ui.theme

import androidx.compose.ui.text.lerp
import androidx.compose.ui.unit.TextUnitType
import com.dawncourse.core.domain.model.AppFontStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/** 覆盖 Material 3 浮动标签使用的主题字阶插值。 */
class ThemeTypographyTest {
    @Test
    fun `三种字体的浮动标签字距均可插值`() {
        AppFontStyle.entries.forEach { fontStyle ->
            val typography = getTypography(fontStyle)
            val label = lerp(typography.bodyLarge, typography.bodySmall, 0.5f)
            val expectedSpacing = typography.bodySmall.fontSize.value * 0.015f / 2

            assertEquals(fontStyle.name, TextUnitType.Sp, label.letterSpacing.type)
            assertEquals(fontStyle.name, expectedSpacing, label.letterSpacing.value, 0.00001f)
        }
    }
}
