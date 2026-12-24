package com.dawncourse.core.domain.model

/**
 * 字体样式枚举
 */
enum class AppFontStyle {
    /** 跟随系统默认 */
    SYSTEM,
    /** 衬线字体 */
    SERIF,
    /** 等宽字体 */
    MONOSPACE
}

/**
 * 应用设置数据类
 *
 * 存储应用程序的全局偏好设置。
 *
 * @property dynamicColor 是否启用动态取色 (Material You)
 * @property wallpaperUri 自定义壁纸的 URI 字符串，null 表示未设置
 * @property transparency 背景透明度 (0.0 - 1.0)，0 表示不透明，1 表示全透明
 * @property fontStyle 全局字体样式偏好
 * @property dividerType 分割线类型
 * @property dividerWidthDp 分割线宽度 (dp)
 * @property dividerColor 分割线颜色 (Hex)
 * @property dividerAlpha 分割线透明度 (0.0 - 1.0)
 * @property courseItemHeightDp 课程项高度 (dp)
 * @property maxDailySections 每日最大节数
 * @property defaultCourseDuration 默认课程持续节数
 * @property sectionTimes 每节课的具体起止时间列表
 * @property cardCornerRadius 课程卡片圆角半径 (dp)
 * @property cardAlpha 课程卡片透明度 (0.0 - 1.0)
 * @property showCourseIcons 是否显示课程图标
 * @property wallpaperMode 壁纸缩放模式
 * @property themeMode 应用主题模式 (跟随系统/亮色/暗色)
 * @property showWeekend 是否显示周末
 * @property showSidebarTime 是否在侧边栏显示时间
 * @property showSidebarIndex 是否在侧边栏显示节次索引
 * @property hideNonThisWeek 是否隐藏非本周课程
 * @property showDateInHeader 是否在表头显示日期
 * @property enableClassReminder 是否启用上课提醒
 * @property reminderMinutes 提前提醒分钟数
 * @property enablePersistentNotification 是否启用常驻通知
 * @property enableAutoMute 是否启用自动静音
 * @property enableWebDavAutoSync 是否启用 WebDAV 自动同步
 * @property lastImportUrl 上次成功网页提取的地址
 * @property blurredWallpaperUri 模糊处理后的壁纸 URI（缓存）
 * @property backgroundBlur 背景模糊半径 (0-100dp)
 * @property backgroundBrightness 背景亮度倍率（0.0–1.5，1.0 为原亮度）
 * @property wallpaperScale 壁纸在原铺放尺寸上的缩放倍率（0.5–2.5）
 * @property wallpaperBlurEffect 壁纸启用模糊时使用的效果
 * @property wallpaperPositionX 横向取景比例，0.5 为居中
 * @property wallpaperPositionY 纵向取景比例，0.5 为居中
 * @property wallpaperTextMode 已加载壁纸时的文字颜色偏好
 */
data class AppSettings(
    val dynamicColor: Boolean = true,
    val wallpaperUri: String? = null,
    /** 背景透明度 (0.0 - 1.0)，0 表示不透明，1 表示全透明 */
    val transparency: Float = 0f,
    val fontStyle: AppFontStyle = AppFontStyle.SYSTEM,
    
    // 分割线设置
    val dividerType: DividerType = DividerType.SOLID,
    val dividerWidthDp: Float = 1f,
    val dividerColor: String = "#E5E7EB",
    val dividerAlpha: Float = 1.0f,
    
    // 显示设置
    /** 课程项高度 (dp)，默认为 64dp 以获得更好的可见性 */
    val courseItemHeightDp: Int = 64,
    val maxDailySections: Int = 12,
    val defaultCourseDuration: Int = 2,
    
    // 时间设置
    val sectionTimes: List<SectionTime> = emptyList(),

    // 视觉设置
    val cardCornerRadius: Int = DEFAULT_CARD_CORNER_RADIUS,
    val cardAlpha: Float = DEFAULT_CARD_ALPHA,
    val showCourseIcons: Boolean = DEFAULT_SHOW_COURSE_ICONS,
    val wallpaperMode: WallpaperMode = WallpaperMode.CROP,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,

    // 课表显示设置
    val showWeekend: Boolean = true,
    val showSidebarTime: Boolean = true,
    val showSidebarIndex: Boolean = true,
    val hideNonThisWeek: Boolean = false,
    val showDateInHeader: Boolean = false,

    // 通知与提醒
    val enableClassReminder: Boolean = false,
    val reminderMinutes: Int = 10,
    val enablePersistentNotification: Boolean = false,
    val enableAutoMute: Boolean = false,
    /** 是否开启 WebDAV 自动同步 */
    val enableWebDavAutoSync: Boolean = false,
    /** WebDAV 自动同步模式（固定日期/间隔） */
    val webDavAutoSyncMode: WebDavAutoSyncMode = WebDavAutoSyncMode.INTERVAL,
    /** 固定日期同步的时间戳（毫秒） */
    val webDavAutoSyncFixedAt: Long = 0L,
    /** 间隔同步数值 */
    val webDavAutoSyncIntervalValue: Int = 24,
    /** 间隔同步单位 */
    val webDavAutoSyncIntervalUnit: WebDavAutoSyncIntervalUnit = WebDavAutoSyncIntervalUnit.HOURS,

    // 导入设置
    val lastImportUrl: String? = null,

    // 更新设置
    val ignoredUpdateVersion: Int = 0,

    // 性能缓存
    val blurredWallpaperUri: String? = null,

    // 自定义背景增强
    /** 背景模糊半径 (0 - 100 dp) */
    val backgroundBlur: Float = 0f,
    /** 背景亮度倍率，1.0 为原亮度。 */
    val backgroundBrightness: Float = 1.0f,
    /** 已保存的课程显示简称，以课程主键为索引。缺项时显示课程原名。 */
    val courseShortNames: Map<Long, String> = emptyMap(),
    /** 自动备份的网络限制，旧设置继续允许移动网络。 */
    val webDavAutoSyncWifiOnly: Boolean = false,
    val wallpaperScale: Float = DEFAULT_WALLPAPER_SCALE,
    val wallpaperBlurEffect: WallpaperBlurEffect = WallpaperBlurEffect.GAUSSIAN,
    val wallpaperPositionX: Float = DEFAULT_WALLPAPER_POSITION,
    val wallpaperPositionY: Float = DEFAULT_WALLPAPER_POSITION,
    val wallpaperTextMode: WallpaperTextMode = WallpaperTextMode.AUTO,
) {
    /** 供壁纸渲染和编辑共同使用的取景设置。 */
    val wallpaperFraming: WallpaperFraming
        get() = WallpaperFraming(wallpaperScale, wallpaperPositionX, wallpaperPositionY)

    /** 可见的自定义简称所引用的课程 ID，用于保护只读课表投影。 */
    fun courseIdsWithShortNames(): Set<Long> = courseShortNames.filterValues(String::isNotBlank).keys

    companion object {
        /** 使用原铺放尺寸。 */
        const val DEFAULT_WALLPAPER_SCALE = 1f
        /** 壁纸缩放倍率下限。 */
        const val MIN_WALLPAPER_SCALE = 0.5f
        /** 壁纸缩放倍率上限。 */
        const val MAX_WALLPAPER_SCALE = 2.5f
        /** 壁纸取景的居中比例。 */
        const val DEFAULT_WALLPAPER_POSITION = 0.5f
        /** 壁纸亮度倍率上限。 */
        const val MAX_BACKGROUND_BRIGHTNESS = 1.5f

        /** 与旧版实际显示的课程卡片一致。 */
        const val DEFAULT_CARD_CORNER_RADIUS = 12
        const val DEFAULT_CARD_ALPHA = 0.9f
        const val DEFAULT_SHOW_COURSE_ICONS = false
    }
}

/**
 * 节次时间数据类
 *
 * @property startTime 开始时间 (格式 "HH:mm")
 * @property endTime 结束时间 (格式 "HH:mm")
 */
data class SectionTime(
    val startTime: String,
    val endTime: String
)

/**
 * 壁纸缩放模式枚举
 */
enum class WallpaperMode {
    /** 裁剪填充 (CenterCrop) */
    CROP, 
    /** 拉伸填充 (FillXY) */
    FILL
}

/** 壁纸启用模糊时的效果类型。 */
enum class WallpaperBlurEffect {
    /** 双轴高斯柔焦。 */
    GAUSSIAN,
    /** 水平方向模糊。 */
    HORIZONTAL,
    /** 垂直方向模糊。 */
    VERTICAL,
}

/**
 * 应用主题模式枚举
 */
enum class AppThemeMode {
    /** 跟随系统 */
    SYSTEM, 
    /** 强制亮色 */
    LIGHT, 
    /** 强制暗色 */
    DARK
}

/**
 * 分割线类型枚举
 */
enum class DividerType {
    /** 实线 */
    SOLID, 
    /** 虚线 */
    DASHED, 
    /** 点线 */
    DOTTED
}

/**
 * WebDAV 自动同步模式
 */
enum class WebDavAutoSyncMode {
    /** 固定日期与时间 */
    FIXED_TIME,
    /** 按固定间隔 */
    INTERVAL
}

/**
 * WebDAV 自动同步间隔单位
 */
enum class WebDavAutoSyncIntervalUnit {
    /** 分钟 */
    MINUTES,
    /** 小时 */
    HOURS,
    /** 天 */
    DAYS
}
