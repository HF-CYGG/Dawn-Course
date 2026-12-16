package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.model.EduFingerprintV1
import com.dawncourse.core.domain.model.EduProbeSignal
import com.dawncourse.feature.import_module.CloudTimetablePreview
import com.dawncourse.feature.import_module.cloudVisibleTimetableScript
import org.json.JSONArray
import org.json.JSONObject

/** 课表投影仅供现有本机解析。探针单独只回传 APK 固定标志的索引。 */
internal data class SmartTimetableCapture(
    val localHtml: String,
    val cloudPreview: CloudTimetablePreview,
    val probes: Set<EduProbeSignal>,
    val pageChanges: List<Int>,
)

internal object WebViewEduFingerprintProbe {
    private const val MAX_LOCAL_HTML_CHARS = 250_000
    private const val MAX_VISIBLE_HTML_CHARS = 64_000
    private const val MAX_JSON_METADATA_CHARS = 2_000

    private val probes = EduFingerprintV1.probes
    private val definitions = JSONArray(probes.map { probe -> JSONArray(listOf(probe.kind.name, probe.value)) })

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

    private val visibleHtmlExpression = cloudVisibleTimetableScript.trimEnd(';')

    /** 同一次求值分别保留本机解析输入和由计算样式约束的可见课表。 */
    fun withTimetableCapture(localCaptureScript: String): String = """
        (function () {
          $inspectRoute
          const probes = $definitions;
          const matched = new Set();
          const changes = [];
          let vpn = null;
          function visit(view, depth, insideVpn) {
            try {
              if (!view || changes.length >= 9) return;
              const doc = view.document;
              const page = inspectRoute(view.location);
              if (!depth && page) vpn = page.vpn;
              const gateway = !depth && page && page.vpn;
              const route = page && (page.wrapped || !gateway) ? page.route : [];
              // 监听学期等页面选择变更，只累计次数，不读任何输入值。
              const key = '__dawnEduCaptureChangesV1';
              if (!Object.prototype.hasOwnProperty.call(doc, key)) {
                let count = 0;
                Object.defineProperty(doc, key, {get: () => count});
                doc.addEventListener('change', () => { ++count; }, true);
              }
              changes.push(doc[key]);
              const login = route.some(part => ['cas', 'authserver', 'oauth2'].includes(part)) ||
                /^(?:login|signin|logintoxk|logon)(?:\.[a-z]+)?${'$'}/.test(route.filter(Boolean).pop() || '');
              if (page && !login && (page.wrapped || (!gateway && !insideVpn))) {
                probes.forEach(([kind, value], index) => {
                  if ((kind === 'ROUTE' && route.includes(value)) ||
                      (kind === 'SELECTOR' && doc.querySelector(value)) ||
                      (kind === 'GLOBAL' && value in view && !doc.getElementById(value))) matched.add(index);
                });
              }
              if (depth < 2) Array.from(doc.querySelectorAll('iframe,frame')).slice(0, 8)
                .forEach(frame => visit(frame.contentWindow, depth + 1, gateway || insideVpn));
            } catch (_) { /* 跨源及已离开页面的框架不可见 */ }
          }
          visit(window, 0, false);
          const localHtml = (${localCaptureScript.trim().trimEnd(';')});
          const visibleHtml = ($visibleHtmlExpression);
          return {localHtml, visibleHtml, probes: Array.from(matched).sort((a, b) => a - b), vpn, changes};
        })();
    """.trimIndent()

    /** Qidi 沿用 v5 可见课表，VPN 标志与这一次实际采集绑定。 */
    val cloudPreviewScript = """
        (function () {
          $inspectRoute
          const page = inspectRoute(window.location);
          return {visibleHtml: ($visibleHtmlExpression), vpn: page ? page.vpn : null};
        })();
    """.trimIndent()

    fun decode(raw: String): SmartTimetableCapture? = runCatching {
        if (raw.length > (MAX_LOCAL_HTML_CHARS + MAX_VISIBLE_HTML_CHARS) * 6 + MAX_JSON_METADATA_CHARS) return null
        val payload = JSONObject(raw)
        val localHtml = (payload.opt("localHtml") as? String)?.takeIf { it.length <= MAX_LOCAL_HTML_CHARS } ?: return null
        val indices = payload.getJSONArray("probes")
        val changes = payload.getJSONArray("changes")
        if (indices.length() > probes.size || changes.length() !in 1..9) return null
        val observed = (0 until indices.length()).mapNotNull { probes.getOrNull(indices.opt(it) as? Int ?: -1) }
        val pageChanges = (0 until changes.length()).map { changes.opt(it) as? Int ?: return null }
        SmartTimetableCapture(localHtml, payload.cloudPreview(), observed.toSet(), pageChanges)
    }.getOrNull()

    fun decodeCloudPreview(raw: String): CloudTimetablePreview? = runCatching {
        if (raw.length > MAX_VISIBLE_HTML_CHARS * 6 + MAX_JSON_METADATA_CHARS) return null
        JSONObject(raw).cloudPreview()
    }.getOrNull()

    private fun JSONObject.cloudPreview(): CloudTimetablePreview = CloudTimetablePreview(
        html = (opt("visibleHtml") as? String)?.takeIf { it.length <= MAX_VISIBLE_HTML_CHARS }.orEmpty(),
        isWebVpn = opt("vpn") as? Boolean,
    )
}
