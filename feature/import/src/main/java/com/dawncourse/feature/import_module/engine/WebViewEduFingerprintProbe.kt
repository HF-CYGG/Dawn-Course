package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.model.EduFingerprintV1
import com.dawncourse.core.domain.model.EduProbeSignal
import com.dawncourse.feature.import_module.ZHENGFANG_DESKTOP_PATH
import com.dawncourse.feature.import_module.ZHENGFANG_MOBILE_PATH
import org.json.JSONArray
import org.json.JSONObject

/** 课表投影仅供现有本机解析。探针单独只回传 APK 固定标志的索引。 */
internal data class SmartTimetableCapture(
    val localHtml: String,
    val isWebVpn: Boolean?,
    val probes: Set<EduProbeSignal>,
    val pageChanges: List<Int>,
    val tableCount: Int,
) : SmartTimetableRead

internal sealed interface SmartTimetableRead

/** 阻断回执只携带固定分类，不包含该次采集的课表或子文档详情。 */
internal enum class SmartTimetableCaptureBlock : SmartTimetableRead {
    /** 子文档中的正方个人课表必须在主文档完成来源和学期复核。 */
    ZHENGFANG_FRAME,

    /** 网页框架超出现有可复核的采集范围。 */
    FRAME_LIMIT,
}

internal object WebViewEduFingerprintProbe {
    private const val MAX_LOCAL_HTML_CHARS = 250_000
    private const val MAX_JSON_METADATA_CHARS = 2_000

    private val probes = EduFingerprintV1.probes
    private val definitions = JSONArray(probes.map { probe -> JSONArray(listOf(probe.kind.name, probe.value)) })
    private val zhengfangPath = JSONObject.quote("^(?:${ZHENGFANG_DESKTOP_PATH.pattern}|${ZHENGFANG_MOBILE_PATH.pattern})$")

    /** 路由片段在页内使用，WebView 回执只保留布尔值和固定证据索引。 */
    internal val inspectRoute = """
        function inspectRoute(location) {
          if (!/^https?:${'$'}/.test(location.protocol) || !location.hostname) return null;
          const parts = location.pathname.toLowerCase().split('/').slice(1, 17).map(s => s.split(';', 1)[0]);
          const offset = parts[0] === 'vpn' && /^\d{1,8}${'$'}/.test(parts[1] || '') ? 2 :
            (['webvpn', 'wengine-vpn'].includes(parts[0]) ? 1 : 0);
          const protocol = parts[offset];
          const http = /^(?:https?|https?-\d{1,5})${'$'}/.test(protocol || '');
          const opaqueHost = /^[0-9a-f]{16,512}${'$'}/.test(parts[offset + 1] || '');
          const wrapped = http && (opaqueHost || offset > 0);
          const vpn = wrapped || offset > 0 || /^webvpn(?:[.-]|${'$'})/i.test(location.hostname);
          const route = wrapped ? parts.slice(offset + (opaqueHost ? 2 : 1)) : parts;
          return {wrapped, vpn, route};
        }
    """.trimIndent()

    /** 同一次求值读取本机解析输入、固定探针和页面变更计数。 */
    fun withTimetableCapture(localCaptureScript: String): String = """
        (function () {
          $inspectRoute
          const probes = $definitions;
          const matched = new Set();
          const changes = [];
          const vpn = inspectRoute(window.location)?.vpn ?? null;
          const zhengfang = new RegExp($zhengfangPath, 'i');
          let tableCount = 0;
          let blocked = null;
          function block(reason) {
            blocked = reason;
            throw new Error(reason);
          }
          function observe(doc, tables) {
            const view = doc.defaultView;
            if (tables.length && doc !== document && /^https?:${'$'}/.test(view.location.protocol) &&
                zhengfang.test(view.location.pathname)) block('zhengfang_frame');
            if (changes.length >= 9) {
              block('frame_limit');
            }
            // 监听学期等页面选择变更，只累计次数，不读任何输入值。
            const key = '__dawnEduCaptureChangesV1';
            if (!Object.prototype.hasOwnProperty.call(doc, key)) {
              let count = 0;
              Object.defineProperty(doc, key, {get: () => count});
              doc.addEventListener('change', () => { ++count; }, true);
            }
            changes.push(doc[key]);
            tableCount += tables.length;
            if (!tables.length) return;

            const page = inspectRoute(view.location);
            if (!page || (!page.wrapped && vpn)) return;
            const route = page.route;
            const login = route.some(part => ['cas', 'authserver', 'oauth2'].includes(part)) ||
              /^(?:login|signin|logintoxk|logon)(?:\.[a-z]+)?${'$'}/.test(route.filter(Boolean).pop() || '');
            if (login) return;
            probes.forEach(([kind, value], index) => {
              if ((kind === 'ROUTE' && route.includes(value)) ||
                  (kind === 'SELECTOR' && tables.some(table => table.matches(value) || table.querySelector(value))) ||
                  (kind === 'GLOBAL' && value in view && !doc.getElementById(value))) matched.add(index);
            });
          }
          const localHtml = (${localCaptureScript.trim().trimEnd(';')})(observe, () => block('frame_limit'));
          if (blocked) return {block: blocked};
          return {localHtml, probes: Array.from(matched).sort((a, b) => a - b), vpn, changes, tableCount};
        })();
    """.trimIndent()

    fun decode(raw: String): SmartTimetableRead? = runCatching {
        if (raw.length > MAX_LOCAL_HTML_CHARS * 6 + MAX_JSON_METADATA_CHARS) return null
        val payload = JSONObject(raw)
        if (payload.has("block")) return when (payload.optString("block")) {
            "zhengfang_frame" -> SmartTimetableCaptureBlock.ZHENGFANG_FRAME
            "frame_limit" -> SmartTimetableCaptureBlock.FRAME_LIMIT
            else -> null
        }
        val localHtml = (payload.opt("localHtml") as? String)?.takeIf { it.length <= MAX_LOCAL_HTML_CHARS } ?: return null
        val indices = payload.getJSONArray("probes")
        val changes = payload.getJSONArray("changes")
        val tableCount = (payload.opt("tableCount") as? Int)?.takeIf { it in 0..24 } ?: return null
        if (indices.length() > probes.size || changes.length() !in 1..9) return null
        val observed = (0 until indices.length()).mapNotNull { probes.getOrNull(indices.opt(it) as? Int ?: -1) }
        val pageChanges = (0 until changes.length()).map { changes.opt(it) as? Int ?: return null }
        SmartTimetableCapture(localHtml, payload.opt("vpn") as? Boolean, observed.toSet(), pageChanges, tableCount)
    }.getOrNull()
}
