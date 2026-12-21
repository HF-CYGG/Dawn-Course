package com.dawncourse.core.domain.model

/**
 * 课表壁纸的取景设置。
 *
 * @property scale 相对于原铺放尺寸的缩放倍率，范围为 0.5–2.5。
 * @property positionX 横向超出视口距离上的取景比例，0 为左端，1 为右端。
 * @property positionY 纵向超出视口距离上的取景比例，0 为上端，1 为下端。
 */
data class WallpaperFraming(
    val scale: Float = AppSettings.DEFAULT_WALLPAPER_SCALE,
    val positionX: Float = AppSettings.DEFAULT_WALLPAPER_POSITION,
    val positionY: Float = AppSettings.DEFAULT_WALLPAPER_POSITION,
)

/** 已加载壁纸时的课表文字颜色偏好。 */
enum class WallpaperTextMode {
    /** 根据壁纸自动选择文字颜色。 */
    AUTO,
    /** 使用白色文字。 */
    WHITE,
    /** 使用黑色文字。 */
    BLACK,
}
