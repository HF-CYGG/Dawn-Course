package com.dawncourse.core.domain.repository

import com.dawncourse.core.domain.model.AppFontStyle
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.WallpaperBlurEffect
import com.dawncourse.core.domain.model.WallpaperFraming
import com.dawncourse.core.domain.model.WallpaperTextMode
import com.dawncourse.core.domain.model.WebDavAutoSyncIntervalUnit
import com.dawncourse.core.domain.model.WebDavAutoSyncMode
import kotlinx.coroutines.flow.Flow

/**
 * 设置数据仓库接口
 *
 * 定义了对应用设置的读取和修改操作。
 */
interface SettingsRepository {
    /**
     * 设置状态流
     *
     * 实时发射最新的应用设置对象 [AppSettings]。
     */
    val settings: Flow<AppSettings>

    /**
     * 当前选中的学期 ID。
     *
     * DataStore 内部以 0 表示用户明确未选择，对外统一映射为 null。
     */
    val selectedSemesterId: Flow<Long?>

    /**
     * 选择一个已存在的学期。
     *
     * @param id 正数形式的学期 ID
     */
    suspend fun selectSemester(id: Long)

    /** 明确清除当前学期选择。 */
    suspend fun clearSelectedSemester()

    /**
     * 仅当选择键尚不存在时，用旧 Room 标记完成一次性桥接。
     *
     * @param legacyId 旧 Room 中稳定选出的学期 ID；null 表示没有旧选择
     */
    suspend fun initializeSelectedSemesterIfUnset(legacyId: Long?)

    /**
     * 设置是否启用动态取色
     *
     * @param enabled 是否启用
     */
    suspend fun setDynamicColor(enabled: Boolean)
    
    /**
     * 设置自定义壁纸 URI。URI 改变时在同一事务中将取景位置重置为居中。
     *
     * @param uri 壁纸文件的 URI 字符串，传入 null 则清除壁纸
     */
    suspend fun setWallpaperUri(uri: String?)

    /**
     * 生成并缓存模糊后的壁纸
     *
     * @param uri 原始壁纸的 URI
     */
    suspend fun generateBlurredWallpaper(uri: String?)
    
    /**
     * 设置背景透明度
     *
     * @param value 透明度值 (0.0 - 1.0)
     */
    suspend fun setTransparency(value: Float)
    
    /**
     * 设置字体样式
     *
     * @param style 字体样式枚举
     */
    suspend fun setFontStyle(style: AppFontStyle)
    
    /**
     * 设置分割线类型
     *
     * @param type 分割线类型枚举
     */
    suspend fun setDividerType(type: com.dawncourse.core.domain.model.DividerType)

    /**
     * 设置分割线宽度
     *
     * @param width 宽度 (dp)
     */
    suspend fun setDividerWidth(width: Float)

    /**
     * 设置分割线颜色
     *
     * @param color 颜色 Hex 字符串
     */
    suspend fun setDividerColor(color: String)

    /**
     * 设置分割线透明度
     *
     * @param alpha 透明度 (0.0 - 1.0)
     */
    suspend fun setDividerAlpha(alpha: Float)

    /**
     * 设置每日最大节数
     *
     * @param count 节数
     */
    suspend fun setMaxDailySections(count: Int)

    /**
     * 设置课程项高度
     *
     * @param height 高度 (dp)
     */
    suspend fun setCourseItemHeight(height: Int)

    /**
     * 设置默认课程时长
     *
     * @param duration 节数
     */
    suspend fun setDefaultCourseDuration(duration: Int)

    /**
     * 清除所有设置
     */
    suspend fun clearAllSettings()

    /**
     * 设置每节课的具体时间
     *
     * @param times 时间列表
     */
    suspend fun setSectionTimes(times: List<com.dawncourse.core.domain.model.SectionTime>)

    /**
     * 设置课程卡片圆角半径
     *
     * @param radius 半径 (dp)
     */
    suspend fun setCardCornerRadius(radius: Int)

    /**
     * 设置课程卡片透明度
     *
     * @param alpha 透明度 (0.0 - 1.0)
     */
    suspend fun setCardAlpha(alpha: Float)

    /**
     * 设置是否显示课程图标
     *
     * @param show 是否显示
     */
    suspend fun setShowCourseIcons(show: Boolean)

    /**
     * 设置壁纸缩放模式
     *
     * @param mode 缩放模式枚举
     */
    suspend fun setWallpaperMode(mode: com.dawncourse.core.domain.model.WallpaperMode)

    /** 设置壁纸相对于原铺放尺寸的缩放倍率，范围为 0.5–2.5。 */
    suspend fun setWallpaperScale(scale: Float)

    /**
     * 当前壁纸 URI 与 [expectedUri] 相符时，原子保存 [framing] 的缩放倍率和两轴位置。
     *
     * 非有限输入使用默认值，其他越界值限幅。壁纸已更换或清除时返回 false，
     * 写入成功时返回 true。存储错误沿用仓储的异常语义。
     */
    suspend fun setWallpaperFraming(expectedUri: String, framing: WallpaperFraming): Boolean

    /** 保存已加载壁纸时的课表文字颜色偏好。 */
    suspend fun setWallpaperTextMode(mode: WallpaperTextMode)

    /** 设置壁纸启用模糊时的效果。 */
    suspend fun setWallpaperBlurEffect(effect: WallpaperBlurEffect)

    /**
     * 设置应用主题模式
     *
     * @param mode 主题模式枚举
     */
    suspend fun setThemeMode(mode: com.dawncourse.core.domain.model.AppThemeMode)

    /**
     * 设置是否显示周末
     *
     * @param show 是否显示
     */
    suspend fun setShowWeekend(show: Boolean)

    /**
     * 设置背景模糊半径
     *
     * @param blur 半径（0–100 dp，0 为关闭）
     */
    suspend fun setBackgroundBlur(blur: Float)

    /**
     * 设置背景亮度
     *
     * @param brightness 亮度倍率（0.0–1.5，1.0 为原亮度）
     */
    suspend fun setBackgroundBrightness(brightness: Float)

    /**
     * 设置是否在侧边栏显示时间
     *
     * @param show 是否显示
     */
    suspend fun setShowSidebarTime(show: Boolean)

    /**
     * 设置是否在侧边栏显示节次索引
     *
     * @param show 是否显示
     */
    suspend fun setShowSidebarIndex(show: Boolean)

    /**
     * 设置是否隐藏非本周课程
     *
     * @param hide 是否隐藏
     */
    suspend fun setHideNonThisWeek(hide: Boolean)

    /**
     * 设置是否在表头显示日期
     *
     * @param show 是否显示
     */
    suspend fun setShowDateInHeader(show: Boolean)

    /**
     * 设置是否启用上课提醒
     *
     * @param enable 是否启用
     */
    suspend fun setEnableClassReminder(enable: Boolean)

    /**
     * 设置提前提醒时间
     *
     * @param minutes 分钟数
     */
    suspend fun setReminderMinutes(minutes: Int)

    /**
     * 设置是否启用常驻通知
     *
     * @param enable 是否启用
     */
    suspend fun setEnablePersistentNotification(enable: Boolean)

    /**
     * 设置是否启用自动静音
     *
     * @param enable 是否启用
     */
    suspend fun setEnableAutoMute(enable: Boolean)

    /**
     * 设置是否启用 WebDAV 自动同步
     *
     * @param enable 是否启用
     */
    suspend fun setEnableWebDavAutoSync(enable: Boolean)

    /**
     * 设置 WebDAV 自动同步模式
     *
     * @param mode 同步模式（固定日期/间隔）
     */
    suspend fun setWebDavAutoSyncMode(mode: WebDavAutoSyncMode)

    /**
     * 设置固定日期同步时间
     *
     * @param timestamp 时间戳（毫秒）
     */
    suspend fun setWebDavAutoSyncFixedAt(timestamp: Long)

    /**
     * 设置间隔同步数值
     *
     * @param value 间隔数值
     */
    suspend fun setWebDavAutoSyncIntervalValue(value: Int)

    /**
     * 设置间隔同步单位
     *
     * @param unit 间隔单位（分钟/小时/天）
     */
    suspend fun setWebDavAutoSyncIntervalUnit(unit: WebDavAutoSyncIntervalUnit)

    /** 设置自动备份是否仅在 Wi-Fi 下运行。 */
    suspend fun setWebDavAutoSyncWifiOnly(wifiOnly: Boolean)

    /**
     * 设置忽略的更新版本号
     *
     * @param versionCode 版本号
     */
    suspend fun setIgnoredUpdateVersion(versionCode: Int)
    
    /**
     * 设置上次成功网页提取的地址
     *
     * @param url 网页地址
     */
    suspend fun setLastImportUrl(url: String)

    /** 为编辑表单读取已落盘的简称，读取失败继续传播，以免把失败当作已清空。 */
    suspend fun getCourseShortName(courseId: Long): String?

    /** 保存指定课程的显示简称。传入空白或 null 时恢复显示原名。 */
    suspend fun setCourseShortName(courseId: Long, shortName: String?)

    /**
     * 设置模糊处理后的壁纸 URI
     *
     * @param uri URI 字符串
     */
    suspend fun setBlurredWallpaperUri(uri: String?)

    /**
     * 批量覆盖设置
     *
     * 用于从云端恢复时一次性写入所有配置项，避免局部写入造成不一致。
     *
     * @param settings 完整的设置对象
     */
    suspend fun setAllSettings(settings: AppSettings)

    /**
     * 在单次 DataStore edit 中原子恢复完整设置与当前学期选择。
     *
     * @param selectedSemesterId 正数表示选择，null 表示显式无选择
     */
    suspend fun restoreAllSettingsAndSelection(settings: AppSettings, selectedSemesterId: Long?)
}
