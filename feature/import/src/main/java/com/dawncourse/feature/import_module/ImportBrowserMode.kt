package com.dawncourse.feature.import_module

import android.content.SharedPreferences
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest
import java.util.Locale

private const val TAISHAN_SCHOOL_ID = "taishan-university-of-science-and-technology"
private const val TAISHAN_HTTPS_ORIGIN = "https://jw.tskjxy.edu.cn"
private val taishanOriginKey = requireNotNull(importBrowserOriginModeKey(TAISHAN_HTTPS_ORIGIN))

/** 浏览档位。自动沿用旧版 UA 修正，显式档位使用当前 WebView 的浏览器版本。 */
internal enum class ImportBrowserMode(val label: Int) {
    AUTO(R.string.import_browser_mode_auto),
    DESKTOP(R.string.import_browser_mode_desktop),
    MOBILE(R.string.import_browser_mode_mobile);

    fun userAgent(defaultUserAgent: String): String {
        val automatic = defaultUserAgent.replace("wv", "")
        val browser = defaultUserAgent.replace("; wv", "").replace("Version/4.0 ", "")
        return when (this) {
            AUTO -> automatic
            DESKTOP -> browser.replaceFirst(Regex("""\([^)]*\)"""), "(X11; Linux x86_64)")
                .replace(" Mobile Safari/", " Safari/")
            MOBILE -> if (" Mobile Safari/" in browser) browser else browser.replace(" Safari/", " Mobile Safari/")
        }
    }

    companion object {
        /** 无记录或任意旧值都回到原有行为。 */
        fun restore(saved: String?): ImportBrowserMode = entries.firstOrNull { it.name == saved } ?: AUTO
    }
}

/**
 * 仅处理已确认的 HTTP(S) 主文档。宽视口设置会遵循网页的 meta，桌面 UA 本身不会覆盖它。
 * 用 WebView 的默认宽视口补齐窄布局，保留站点的固定宽视口，并在历史文档回用时恢复原值。
 */
internal fun importBrowserViewportScript(url: String, mode: ImportBrowserMode): String = """
    (function (expected, desktop) {
        if (window.top !== window || !document.head) return;
        const current = new URL(location.href);
        current.hash = '';
        if (current.href !== new URL(expected).href) return;

        const desktopWidth = 980;
        const wide = 'width=' + desktopWidth;
        const originals = document.__dawnImportViewport;
        if (!desktop) {
            if (!originals) return;
            for (const [tag, content] of originals) {
                if (tag.isConnected && tag.content === wide) tag.content = content;
            }
            delete document.__dawnImportViewport;
            return;
        }

        if (document.documentElement.clientWidth >= desktopWidth) return;
        const tags = document.head.querySelectorAll('meta[name="viewport" i][content]');
        const tag = tags[tags.length - 1];
        if (!tag || tag.content === wide) return;
        // 仅保留达到桌面目标的固定宽度。手机页也可能用具体数字声明窄视口。
        const fixedWidth = /(?:^|[;,\s])width\s*=\s*([1-9]\d*(?:\.\d+)?)\s*(?:$|[;,\s])/i.exec(tag.content);
        if (fixedWidth && Number(fixedWidth[1]) >= desktopWidth) return;
        const changed = originals || (document.__dawnImportViewport = new Map());
        changed.set(tag, tag.content);
        tag.content = wide;
    })(${JSONObject.quote(url.substringBefore('#'))}, ${mode == ImportBrowserMode.DESKTOP});
""".trimIndent()

/** 手机档位可直接打开已验证的泰山手机课表。一次导航发生回退时由调用方关闭再次尝试。 */
internal fun importBrowserMobileModeEntry(
    mode: ImportBrowserMode,
    currentUrl: String,
    entryKey: String?,
    adapter: SchoolCatalogAdapter?,
    acceptsZhengfang: Boolean,
    allowMobileEntry: Boolean = true,
): String? {
    if (mode != ImportBrowserMode.MOBILE || !allowMobileEntry) return null
    val desktop = taishanZhengfangPage(currentUrl) ?: return null
    if (!allowsTaishanZhengfangMobileControls(adapter, entryKey, acceptsZhengfang)) return null
    val mobile = TAISHAN_ZHENGFANG_MOBILE_OVERVIEW
    return mobile.takeIf {
        desktop == zhengfangV9DesktopEntry(mobile, "1", adapter) ||
            desktop == zhengfangV9DesktopEntry(mobile, "2", adapter)
    }
}

/** 只替换有用户手势的泰山站内 GET。主帧和入口归属仍由 WebView 调用方核对。 */
internal fun isTaishanMobileEntryLink(method: String, hasGesture: Boolean, isRedirect: Boolean, currentUrl: String?): Boolean =
    method == "GET" && hasGesture && !isRedirect &&
        currentUrl?.let(SchoolCatalogUrls::httpsOrigin) == TAISHAN_ZHENGFANG_ORIGIN

/** 偏好中只写入口键和档位，网页会话本身仍保存在当前 WebView。 */
internal class ImportBrowserModePreferences(private val preferences: SharedPreferences) {
    fun read(entry: String?): ImportBrowserMode = readWithDefault(entry, originDefault(entry))

    private fun originDefault(entry: String?): ImportBrowserMode =
        if (entry == taishanOriginKey) ImportBrowserMode.MOBILE else ImportBrowserMode.AUTO

    private fun readWithDefault(entry: String?, defaultMode: ImportBrowserMode): ImportBrowserMode {
        // 已存的 AUTO 和旧版未知值保留原有语义，仅缺少记录时应用入口默认值。
        val saved = entry?.let { preferences.getString(it, null) } ?: return defaultMode
        return ImportBrowserMode.restore(saved)
    }

    fun write(entry: String, mode: ImportBrowserMode) {
        preferences.edit().putString(entry, mode.name).apply()
    }

    fun initialEntry(schoolId: String?): ImportBrowserModeEntry {
        val key = schoolId?.let { "school:$it" }
        return ImportBrowserModeEntry(key, read(key))
    }

    /** 仅由初始入口和地址栏提交调用。站内跳转、SSO 与重定向沿用当前入口。 */
    fun submitAddress(entry: ImportBrowserModeEntry, schoolId: String?, url: String): ImportBrowserModeEntry {
        if (schoolId != null) {
            if (schoolId != TAISHAN_SCHOOL_ID || entry.key != "school:$schoolId" || entry.schoolEntryDefault != null) {
                return entry
            }
            // 校目录的偏好键仍按学校保存，首次请求的默认档位须同时核对实际登录来源。
            val defaultMode = if (SchoolCatalogUrls.httpsOrigin(url) == TAISHAN_HTTPS_ORIGIN) {
                ImportBrowserMode.MOBILE
            } else ImportBrowserMode.AUTO
            return restore(entry.copy(schoolEntryDefault = defaultMode))
        }
        val key = importBrowserOriginModeKey(url)
        if (key == entry.key) return entry
        if (key != null && entry.selectedBeforeAddress) {
            write(key, entry.mode)
            return ImportBrowserModeEntry(key, entry.mode)
        }
        return ImportBrowserModeEntry(key, read(key))
    }

    fun select(entry: ImportBrowserModeEntry, mode: ImportBrowserMode): ImportBrowserModeEntry {
        entry.key?.let { write(it, mode) }
        return entry.copy(mode = mode, selectedBeforeAddress = entry.key == null)
    }

    fun restore(entry: ImportBrowserModeEntry): ImportBrowserModeEntry =
        entry.key?.let { key ->
            entry.copy(mode = readWithDefault(key, entry.schoolEntryDefault ?: originDefault(key)))
        } ?: entry
}

/** 当前入口及已生效的档位。首次输入地址前的选择只绑定到首个可识别的入口。 */
internal data class ImportBrowserModeEntry(
    val key: String?,
    val mode: ImportBrowserMode,
    val selectedBeforeAddress: Boolean = false,
    /** 由泰山目录的首地址确定。未绑定时为空，随后沿用同一会话的入口默认档位。 */
    val schoolEntryDefault: ImportBrowserMode? = null,
)

/** 用本次 WebView 的快照下标和地址识别历史条目，两个入口可以到达同一个 SSO 页面。 */
internal data class ImportBrowserHistoryAddress(val url: String?, val originalUrl: String?)

/** 只给真实浏览历史记录入口归属，地址和归属都仅在当前浏览器的内存中使用。 */
internal class ImportBrowserModeHistory {
    private data class Item(val address: ImportBrowserHistoryAddress?, val entry: ImportBrowserModeEntry?)

    private var items = emptyList<Item>()

    fun record(addresses: List<ImportBrowserHistoryAddress?>, currentIndex: Int, entry: ImportBrowserModeEntry) {
        val previous = items
        val previousAddresses = previous.map(Item::address)
        // 达到 Chromium 的历史容量时，新条目入栈会挤掉最早一项。
        val removedOldest = addresses.size > 1 && addresses.size == previous.size && currentIndex == addresses.lastIndex &&
            addresses.dropLast(1) != previousAddresses.dropLast(1) &&
            addresses.dropLast(1) == previousAddresses.drop(1)
        val offset = if (removedOldest) 1 else 0
        items = addresses.mapIndexed { index, address ->
            val owner = if (index == currentIndex) entry
            else previous.getOrNull(index + offset)?.takeIf { it.address == address }?.entry
            Item(address, owner)
        }
    }

    fun entryAt(index: Int, address: ImportBrowserHistoryAddress): ImportBrowserModeEntry? =
        items.getOrNull(index)?.takeIf { it.address == address }?.entry

    fun clear() {
        items = emptyList()
    }
}

/** 一次重载先暂用新 UA，收到新文档的可见回执后才发布选择。 */
internal data class ImportBrowserModeReload(
    val mode: ImportBrowserMode,
    val started: Boolean = false,
) {
    val visibleMode: ImportBrowserMode? get() = mode.takeIf { started }
}

/** 前一次异步后退尚未更新历史时，新的系统 Back 仍由导入浏览器消费。 */
internal enum class ImportBrowserBackAction { WAIT, PAGE, ROOT_PROMPT }

internal fun importBrowserBackAction(pending: Boolean, canGoBack: () -> Boolean): ImportBrowserBackAction = when {
    pending -> ImportBrowserBackAction.WAIT
    canGoBack() -> ImportBrowserBackAction.PAGE
    else -> ImportBrowserBackAction.ROOT_PROMPT
}

/** 加载中修改 UA 会由 Chromium 重启加载，所以只在空闲且合法的页面主动重载。 */
internal fun importBrowserModeReloadUrl(allowedUrl: String?, loading: Boolean, progress: Int): String? =
    allowedUrl?.takeIf { !loading && progress == 100 }

/** 通用入口的偏好按精确 origin 隔离。键只包含摘要，路径、查询和片段均不参与。 */
internal fun importBrowserOriginModeKey(url: String): String? {
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val defaultPort = when (scheme) {
        "https" -> 443
        "http" -> 80
        else -> return null
    }
    if (uri.rawUserInfo != null) return null
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    val port = if (uri.port == -1) defaultPort else uri.port
    if (port !in 1..65535) return null
    val origin = "$scheme://$host:$port"
    val digest = MessageDigest.getInstance("SHA-256").digest(origin.toByteArray(Charsets.UTF_8))
    return "origin:" + digest.joinToString("") { "%02x".format(it) }
}
