package com.dawncourse.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.tabularNumbers
import java.util.Locale

/** 网格线使用的十枚柔和预设色。 */
private val gridLinePresets = listOf(
    Color(0xFFD6DEE8), Color(0xFFAEBFD0), Color(0xFFA9C7D8), Color(0xFFA9CFCC), Color(0xFFB4CDB2),
    Color(0xFFD1D3A8), Color(0xFFE6C9A2), Color(0xFFE6B7AC), Color(0xFFDDB6C8), Color(0xFFC7BDD9),
)
private val presetCheckColor = Color(0xFF252628)

/**
 * 颜色选择对话框
 *
 * 提供基于 HSV (色相、饱和度、亮度) 的颜色选择器。
 * 包含实时预览和三个滑动条。
 *
 * @param initialColor 初始颜色
 * @param onDismiss 取消回调
 * @param onConfirm 确认回调，返回选中的颜色
 */
@Composable
fun ColorPickerDialog(
    initialColor: Color,
    onDismiss: () -> Unit,
    onConfirm: (Color) -> Unit,
) {
    // 初始化 HSV 值
    val initialHsv = remember(initialColor) { initialColor.toHsv() }
    var hue by remember(initialColor) { mutableFloatStateOf(initialHsv[0]) }
    var saturation by remember(initialColor) { mutableFloatStateOf(initialHsv[1]) }
    var value by remember(initialColor) { mutableFloatStateOf(initialHsv[2]) }
    var hex by remember(initialColor) { mutableStateOf(initialColor.toHex()) }

    val hexColor = parseGridHex(hex)
    val currentColor = hexColor ?: Color.hsv(hue, saturation, value)

    fun applyColor(color: Color) {
        val hsv = color.toHsv()
        hue = hsv[0]
        saturation = hsv[1]
        value = hsv[2]
    }

    DawnFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.profile_v2_color_title),
        error = if (hexColor == null) stringResource(R.string.profile_v2_color_invalid_hex) else null,
        actions = { actionsEnabled ->
          Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.profile_management_cancel)) }
            Button(enabled = actionsEnabled && hexColor != null, onClick = { hexColor?.let(onConfirm) }) {
                Text(stringResource(R.string.profile_v2_confirm))
            }
          }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // 同一颜色在明暗背景下的网格线效果。
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(Color(0xFFF7F7F7), Color(0xFF202124)).forEach { background ->
                    Box(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(8.dp)).background(background), contentAlignment = Alignment.Center) {
                        Spacer(Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(2.dp).background(currentColor))
                    }
                }
            }
            // 颜色预览
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(currentColor)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                )
                OutlinedTextField(
                    value = hex,
                    onValueChange = { text ->
                        hex = text
                        parseGridHex(text)?.let(::applyColor)
                    },
                    label = { Text(stringResource(R.string.profile_v2_color_hex)) },
                    supportingText = if (hexColor != null) null else {
                        { Text(stringResource(R.string.profile_v2_color_invalid_hex)) }
                    },
                    isError = hexColor == null,
                    shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                    textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.profile_v2_color_presets), style = MaterialTheme.typography.titleSmall)
                BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
                    // 常规宽度分两行均铺，极窄时优先保留色块的触控宽度。
                    val columns = ((maxWidth + 4.dp) / 52.dp).toInt().coerceIn(1, 5)
                    Column {
                        gridLinePresets.chunked(columns).forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                row.forEach { preset ->
                                    key(preset) {
                                        ColorPreset(preset, hexColor == preset, Modifier.weight(1f)) {
                                            applyColor(preset)
                                            hex = preset.toHex()
                                        }
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }

            // 颜色滑杆
            Column {
                // 色相
                ColorSlider(
                    value = hue,
                    onValueChange = {
                        hue = it
                        hex = Color.hsv(hue, saturation, value).toHex()
                    },
                    range = 0f..360f,
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red,
                        ),
                    ),
                    label = stringResource(R.string.profile_v2_color_hue),
                )

                // 饱和度
                ColorSlider(
                    value = saturation,
                    onValueChange = {
                        saturation = it
                        hex = Color.hsv(hue, saturation, value).toHex()
                    },
                    range = 0f..1f,
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.hsv(hue, 0f, value), Color.hsv(hue, 1f, value)),
                    ),
                    label = stringResource(R.string.profile_v2_color_saturation),
                )

                // 亮度
                ColorSlider(
                    value = value,
                    onValueChange = {
                        value = it
                        hex = Color.hsv(hue, saturation, value).toHex()
                    },
                    range = 0f..1f,
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Black, Color.hsv(hue, saturation, 1f)),
                    ),
                    label = stringResource(R.string.profile_v2_color_value),
                )
            }
        }
    }
}

/** 保留选中色标记、无障碍名称以及整列的触控区域。 */
@Composable
private fun ColorPreset(preset: Color, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val label = stringResource(R.string.profile_v2_color_preset, preset.toHex())
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall)
    Box(
        modifier = modifier.heightIn(min = 48.dp)
            .pressScale(interactionSource)
            .clip(shape)
            .selectable(selected, interactionSource, ripple(), role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(36.dp).background(preset, shape).border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = shape,
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = presetCheckColor)
        }
    }
}

/** 自定义值沿用不透明 RGB，接受带或不带井号的六位十六进制。 */
private fun parseGridHex(input: String): Color? {
    val digits = input.trim().removePrefix("#")
    if (digits.length != 6 || digits.any { it !in '0'..'9' && it !in 'A'..'F' && it !in 'a'..'f' }) return null
    return Color(0xFF000000.toInt() or digits.toInt(16))
}

private fun Color.toHex(): String = String.format(Locale.ROOT, "#%06X", toArgb() and 0xFFFFFF)

private fun Color.toHsv(): FloatArray = FloatArray(3).also { android.graphics.Color.colorToHSV(toArgb(), it) }

/**
 * 颜色滑杆
 *
 * @param value 当前数值
 * @param onValueChange 数值变化回调
 * @param range 数值范围
 * @param brush 渐变画刷
 * @param label 标签文本
 */
@Composable
private fun ColorSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    brush: Brush,
    label: String,
) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 8.dp),
        )
        Box(contentAlignment = Alignment.Center) {
            // 渐变轨道背景
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(brush),
            )
            // 使用透明滑杆承接拖动交互
            Slider(
                value = value,
                onValueChange = onValueChange,
                valueRange = range,
                modifier = Modifier.semantics { contentDescription = label },
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent,
                ),
            )
        }
    }
}
