package com.dawncourse.core.ui.util

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.dawncourse.core.domain.model.Course

/**
 * 课程卡片的语义化双态配色包
 *
 * 针对浅色/深色主题分别派生容器底色、同色系主文字、弱化副文字、强调竖条与极细内描边，
 * 既保留用户自定义色或莫兰迪预设色相，又避免深色模式下浅色卡片刺眼发飘。
 */
data class CourseCardPalette(
    val container: Color,
    val content: Color,
    val secondaryContent: Color,
    val accent: Color,
    val border: Color,
)

/**
 * 课程颜色工具类
 *
 * 实现基于 HSL 模型的颜色分配与深浅主题自适应派生算法，确保相邻课程颜色区分清晰且舒适耐看。
 */
object CourseColorUtils {

    // 11 套预设配色方案 (Macaron / Morandi Style)
    // 保持既有顺序与数量，确保散列回归测试与老用户课程配色稳定
    private val PRESET_COLORS = listOf(
        "#E8DEF8", // 浅紫
        "#F2E7FE",
        "#C4E7FF", // 浅蓝
        "#C3EED0", // 浅绿
        "#FDE2E4", // 浅粉
        "#FFF4DE", // 浅黄
        "#D7E8CD", // 莫兰迪绿
        "#EAD5D5", // 莫兰迪粉
        "#D8E2DC", // 莫兰迪青
        "#FFE5D9", // 莫兰迪橙
        "#ECE4DB", // 莫兰迪灰
    )

    /**
     * 获取课程预设色列表（用于颜色选择器与课表展示统一）
     */
    fun getPresetColors(): List<String> = PRESET_COLORS

    /**
     * 为课程获取显示颜色
     *
     * 如果课程已有自定义颜色，则使用之；否则根据课程名称与教师稳定散列分配。
     */
    fun getCourseColor(course: Course): String {
        if (course.color.isNotEmpty()) {
            return course.color
        }
        return generateColor(course.name, course.teacher)
    }

    /**
     * 根据名称和教师生成颜色（用于导入预览等没有完整 Course 对象的场景）
     */
    fun generateColor(name: String, teacher: String?): String {
        val hash = (name + (teacher ?: "")).hashCode()
        val index = Math.floorMod(hash, PRESET_COLORS.size)
        return PRESET_COLORS[index]
    }

    /**
     * 将十六进制色串安全解析为 Compose Color
     */
    fun parseColor(colorHex: String): Color {
        return try {
            Color(android.graphics.Color.parseColor(colorHex))
        } catch (e: Exception) {
            Color(android.graphics.Color.parseColor(PRESET_COLORS[0]))
        }
    }

    /**
     * 根据原始课程色与当前深浅主题，派生可读、有层次的卡片语义配色
     *
     * @param rawColor 课程预设色或用户自定义色
     * @param isDarkTheme 当前界面是否处于深色主题
     * @param alpha 卡片不透明度（用户设置）
     */
    fun resolveCardPalette(
        rawColor: Color,
        isDarkTheme: Boolean,
        alpha: Float = 1f,
    ): CourseCardPalette {
        val safeAlpha = alpha.coerceIn(0f, 1f)
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(rawColor.toArgb(), hsl)
        val hue = hsl[0]
        val sat = hsl[1]
        val light = hsl[2]

        return if (isDarkTheme) {
            // 深色主题：将高亮马卡龙底压低至沉稳深调色，并配以柔和同色系浅字与细微高光描边
            val containerLightness = if (light > 0.55f) 0.25f else light.coerceIn(0.18f, 0.34f)
            val containerSat = (sat * 0.72f).coerceIn(0.18f, 0.52f)
            val containerColor = Color(
                ColorUtils.HSLToColor(floatArrayOf(hue, containerSat, containerLightness)),
            ).copy(alpha = safeAlpha)

            val contentColor = Color(
                ColorUtils.HSLToColor(floatArrayOf(hue, (sat * 0.45f).coerceAtMost(0.45f), 0.92f)),
            )
            val accentColor = Color(
                ColorUtils.HSLToColor(floatArrayOf(hue, (sat * 0.95f).coerceIn(0.45f, 0.78f), 0.68f)),
            )
            CourseCardPalette(
                container = containerColor,
                content = contentColor,
                secondaryContent = contentColor.copy(alpha = 0.76f),
                accent = accentColor,
                border = accentColor.copy(alpha = 0.24f),
            )
        } else {
            // 浅色主题：保留原有马卡龙清新色调，文字用同色系深沉色，边缘加极细同色半透明内描边
            val containerColor = rawColor.copy(alpha = safeAlpha)
            val isLightBase = light >= 0.48f
            val contentColor = if (isLightBase) {
                Color(ColorUtils.HSLToColor(floatArrayOf(hue, (sat * 0.65f).coerceAtMost(0.55f), 0.17f)))
            } else {
                Color.White
            }
            val accentColor = Color(
                ColorUtils.HSLToColor(floatArrayOf(hue, (sat * 1.15f).coerceIn(0.38f, 0.72f), 0.42f)),
            )
            CourseCardPalette(
                container = containerColor,
                content = contentColor,
                secondaryContent = contentColor.copy(alpha = 0.76f),
                accent = accentColor,
                border = accentColor.copy(alpha = 0.20f),
            )
        }
    }

    /**
     * 根据背景色计算最佳文本颜色（黑或白）
     */
    fun getBestContentColor(backgroundColor: Color): Color {
        val luminance = 0.2126f * backgroundColor.red + 0.7152f * backgroundColor.green + 0.0722f * backgroundColor.blue
        return if (luminance > 0.5f) Color.Black else Color.White
    }
}
