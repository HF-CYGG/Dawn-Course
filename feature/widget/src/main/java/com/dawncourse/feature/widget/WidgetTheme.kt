package com.dawncourse.feature.widget

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.glance.color.ColorProvider
import androidx.glance.text.FontWeight
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle

/**
 * 方案 C 液态通透时间轴小组件视觉令牌。
 *
 * 桌面表面采用固定浅/深色前景与层级表面，避免启动器动态取色在复杂壁纸下破坏可读性。
 */
internal object WidgetTheme {
    val text = ColorProvider(day = Color(0xFF0F172A), night = Color(0xFFF8FAFC))
    val secondary = ColorProvider(day = Color(0xFF475569), night = Color(0xFFCBD5E1))
    val muted = ColorProvider(day = Color(0xFF64748B), night = Color(0xFF94A3B8))
    val live = ColorProvider(day = Color(0xFF047857), night = Color(0xFF6EE7B7))
    val liveDot = ColorProvider(day = Color(0xFF10B981), night = Color(0xFF34D399))
    val pill = ColorProvider(day = Color(0x120F172A), night = Color(0x1FFFFFFF))
    val pillText = ColorProvider(day = Color(0xFF545B66), night = Color(0xFFCBD5E1))
    val track = ColorProvider(day = Color(0x140F172A), night = Color(0x1FFFFFFF))

    private val liveBackground = ColorProvider(day = Color(0x2410B981), night = Color(0x3334D399))
    private val soon = ColorProvider(day = Color(0xFF1D4ED8), night = Color(0xFFBFDBFE))
    private val soonBackground = ColorProvider(day = Color(0x1F2563EB), night = Color(0x333B82F6))

    /** 顶栏左侧大号教学周标题（如「第 8 周」）。 */
    val weekHeading = TextStyle(color = text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    /** 顶栏次级日期文案（如「周五 · 1月30日」）。 */
    val dateSubtitle = TextStyle(color = muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    /** 顶栏右侧切换胶囊文案（如「看明日」）。 */
    val togglePillText = TextStyle(color = pillText, fontSize = 11.sp, fontWeight = FontWeight.Medium)

    /** 小尺寸与次级标题。 */
    val heading = TextStyle(color = text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    /** 首节高亮玻璃内卡的课程名称。 */
    val courseTitle = TextStyle(color = text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    /** 后续紧凑行的课程名称。 */
    val compactTitle = TextStyle(color = text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    /** 紧凑行左侧开课时间。 */
    val compactTime = TextStyle(color = secondary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    /** 首节左侧结束时间（弱化次级显示）。 */
    val endTime = TextStyle(color = muted, fontSize = 10.sp)
    /** 地点、教师及辅助说明文字。 */
    val detail = TextStyle(color = muted, fontSize = 11.sp)
    /** 紧凑行右侧地点文字（右对齐）。 */
    val locationEnd = TextStyle(color = muted, fontSize = 11.sp, textAlign = TextAlign.End)
    /** 溢出提示与底栏统计文案。 */
    val overflow = TextStyle(color = muted, fontSize = 10.sp, textAlign = TextAlign.End)

    /** 首节左侧开课时间：进行中/即将开始时沿用课程强调色高亮，其余保持主文字色。 */
    fun featuredStartTime(course: WidgetCourseItem, highlighted: Boolean): TextStyle = TextStyle(
        color = if (highlighted) accent(course) else text,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
    )

    fun badgeText(isLive: Boolean) = TextStyle(
        color = if (isLive) live else soon,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
    )

    fun badgeBackground(isLive: Boolean) = if (isLive) liveBackground else soonBackground
    fun accent(course: WidgetCourseItem) = ColorProvider(day = course.accentColorLight, night = course.accentColorDark)

    /** 旧系统和高对比度文字模式下退回不透明实色底板，深浅色由资源限定符自动切换。 */
    fun shell(context: Context): Int = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) == 1
    ) {
        R.drawable.bg_widget_solid_shell
    } else {
        R.drawable.bg_widget_glass_shell
    }
}
