package com.dawncourse.core.ui.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette

/** 图标底板和业务状态使用的色调。 */
enum class DawnGlyphTone { Primary, Secondary, Tertiary, Amber, Teal, Danger, Neutral }

/** 配对的容器色与前景色，可直接用于状态胶囊和自定义 Surface。 */
@Immutable
data class DawnToneColors(val containerColor: Color, val contentColor: Color)

/** 共享的深浅主题语义色。中性状态使用块级表面，图标底板使用内嵌表面。 */
@Composable
fun dawnGlyphColors(tone: DawnGlyphTone): DawnToneColors {
    val scheme = MaterialTheme.colorScheme
    if (LocalDawnToolsAppearance.current) {
        val dark = scheme.background.luminance() < 0.5f
        val surfaces = rememberDawnSettingsSurfacePalette()
        return when (tone) {
            DawnGlyphTone.Primary -> if (dark) DawnToneColors(Color(0xFF1F3B57), Color(0xFF9ACBFF))
            else DawnToneColors(scheme.primaryContainer, scheme.onPrimaryContainer)
            DawnGlyphTone.Teal -> if (dark) DawnToneColors(Color(0xFF153C33), Color(0xFF8BE0C6))
            else DawnToneColors(Color(0xFFD3F2E7), Color(0xFF135247))
            DawnGlyphTone.Amber -> if (dark) DawnToneColors(Color(0xFF473505), Color(0xFFFFDA7E))
            else DawnToneColors(Color(0xFFFFE7AD), Color(0xFF543A00))
            DawnGlyphTone.Tertiary -> if (dark) DawnToneColors(Color(0xFF2B2D4E), Color(0xFFC4C9FF))
            else DawnToneColors(Color(0xFFE4E6FF), Color(0xFF2F356E))
            DawnGlyphTone.Secondary -> if (dark) DawnToneColors(Color(0xFF263544), Color(0xFFB7D0E8))
            else DawnToneColors(Color(0xFFDCE8F4), Color(0xFF23394D))
            DawnGlyphTone.Danger -> if (dark) DawnToneColors(Color(0xFF4A2024), Color(0xFFFFB4AB))
            else DawnToneColors(Color(0xFFFFDAD6), Color(0xFF8C1D18))
            DawnGlyphTone.Neutral ->
                DawnToneColors(if (dark) surfaces.inset else surfaces.block, scheme.onSurfaceVariant)
        }
    }
    return when (tone) {
        DawnGlyphTone.Primary -> DawnToneColors(scheme.primaryContainer, scheme.onPrimaryContainer)
        DawnGlyphTone.Secondary, DawnGlyphTone.Teal ->
            DawnToneColors(scheme.secondaryContainer, scheme.onSecondaryContainer)
        DawnGlyphTone.Tertiary -> DawnToneColors(scheme.tertiaryContainer, scheme.onTertiaryContainer)
        DawnGlyphTone.Amber -> if (scheme.background.luminance() < 0.5f) {
            DawnToneColors(Color(0xFF4C3608), Color(0xFFFFDEA0))
        } else {
            DawnToneColors(Color(0xFFFFE5AA), Color(0xFF523800))
        }
        DawnGlyphTone.Danger -> DawnToneColors(scheme.errorContainer, scheme.onErrorContainer)
        DawnGlyphTone.Neutral ->
            DawnToneColors(rememberDawnSettingsSurfacePalette().block, scheme.onSurfaceVariant)
    }
}
