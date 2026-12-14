package com.dawncourse.feature.update

import androidx.compose.ui.graphics.Color
import com.google.gson.annotations.SerializedName

/**
 * 更新类型枚举
 * 用于区分不同类型的应用更新，并在 UI 上显示不同的标签和颜色
 * @property label 显示在 UI 上的标签文本
 * @property colorHex 对应的颜色十六进制值
 */
enum class UpdateType(val label: String, val colorHex: Long) {
    /** 标准更新：常规的功能迭代和优化 */
    @SerializedName("standard")
    STANDARD("标准更新", 0xFF2196F3), // Blue

    /** 问题修复：主要修复已知 Bug */
    @SerializedName("bugfix")
    BUG_FIX("问题修复", 0xFF4CAF50), // Green

    /** 安全更新：修复安全漏洞，建议用户尽快更新 */
    @SerializedName("security")
    SECURITY("漏洞修复", 0xFFF44336), // Red

    /** 功能更新：引入了新的功能特性 */
    @SerializedName("feature")
    FEATURE("功能更新", 0xFF9C27B0), // Purple

    /** 重大更新：包含架构调整或大量新功能 */
    @SerializedName("major")
    MAJOR("重要更新", 0xFFFF9800); // Orange

    /**
     * 获取对应的 Compose Color 对象
     * @return Color 对象
     */
    fun getColor(): Color = Color(colorHex)
}

/**
 * 单个 APK 下载镜像线路配置（如 CNB 国内高速、GitCode 国内备用、GitHub Releases）。
 */
data class UpdateMirror(
    @SerializedName("label") val label: String? = null,
    @SerializedName("url") val url: String,
    @SerializedName("provider") val provider: String? = null,
    @SerializedName("priority") val priority: Int = 100
)

/**
 * 特定 CPU 架构（ABI）安装包元数据（如 arm64-v8a / armeabi-v7a）。
 */
data class UpdateAbiPackage(
    @SerializedName("sha256") val sha256: String? = null,
    @SerializedName("fileSize") val fileSize: Long = 0L,
    @SerializedName("mirrors") val mirrors: List<UpdateMirror>? = null
)

/**
 * 更新信息实体类
 * 用于解析服务端返回的版本信息 JSON（同时向后兼容 1.0.6.x 精简元数据与多源/ABI 扩展元数据）。
 *
 * @property versionCode 版本号（整数），用于比较版本新旧
 * @property versionName 版本名称（字符串），用于展示
 * @property isForce 是否强制更新，如果是，用户无法跳过
 * @property title 更新标题
 * @property content 更新内容详情
 * @property downloadUrl 安装包主下载地址（老客户端兼容入口）
 * @property releaseDate 发布日期
 * @property sha256 文件校验值；解析层允许为空，但应用内下载安装会强制要求合法值
 * @property type 更新类型，默认为标准更新
 * @property fileSize 通用安装包字节大小（可选）
 * @property minSupportedVersionCode 最低兼容版本号；本地版本低于此值时精准强制更新
 * @property downloadPageUrl 全部线路失败时的安全浏览器下载落地页地址（可选）
 * @property channel 发布通道（stable / beta）
 * @property mirrors 通用包多镜像直链列表（按优先级容灾切换）
 * @property abiPackages 分 ABI 专包映射（如 arm64-v8a，按设备架构自动匹配）
 */
data class UpdateInfo(
    @SerializedName("versionCode") val versionCode: Int,
    @SerializedName("versionName") val versionName: String,

    // 映射 JSON 中的 forceUpdate
    @SerializedName("forceUpdate") val isForce: Boolean = false,

    @SerializedName("title") val title: String?,

    // 映射 JSON 中的 updateContent
    @SerializedName("updateContent") val content: String?,

    @SerializedName("downloadUrl") val downloadUrl: String,

    // 映射 JSON 中的 date
    @SerializedName("date") val releaseDate: String?,

    @SerializedName("sha256") val sha256: String? = null,

    // 新增更新类型，默认为标准更新
    @SerializedName("type") val type: UpdateType = UpdateType.STANDARD,

    @SerializedName("fileSize") val fileSize: Long = 0L,

    @SerializedName("minSupportedVersionCode") val minSupportedVersionCode: Int = 0,

    @SerializedName("downloadPageUrl") val downloadPageUrl: String? = null,

    @SerializedName("channel") val channel: String? = null,

    @SerializedName("mirrors") val mirrors: List<UpdateMirror>? = null,

    @SerializedName("abiPackages") val abiPackages: Map<String, UpdateAbiPackage>? = null
) {
    /** 判定对指定本地版本是否必须强制更新（兼容全局 forceUpdate 与精准 minSupportedVersionCode）。 */
    fun isForceRequiredFor(currentVersionCode: Long): Boolean {
        return isForce || (minSupportedVersionCode > 0 && currentVersionCode in 1L until minSupportedVersionCode.toLong())
    }
}
