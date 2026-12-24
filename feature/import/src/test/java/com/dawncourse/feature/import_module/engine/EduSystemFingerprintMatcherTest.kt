package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.model.EduFingerprintCatalog
import com.dawncourse.core.domain.model.EduFingerprintSignal
import com.dawncourse.core.domain.model.EduFingerprintSystem
import com.dawncourse.core.domain.model.EduFingerprintV1
import com.dawncourse.core.domain.model.EduFingerprintVariant
import com.dawncourse.core.domain.model.EduProbeSignal
import com.dawncourse.core.domain.model.EduSignalKind
import com.dawncourse.core.domain.model.SchoolSystemType
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import java.io.File
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EduSystemFingerprintMatcherTest {
    @Test
    fun sharedServerCasesUseSameWeightsThresholdsAndTieBreakers() {
        val catalog = readCatalog()
        val fixtures = read("app/src/test/resources/edu_fingerprint_v1_cases.json")
        assertEquals(catalog.revision, fixtures.getInt("catalogRevision"))
        fixtures.getJSONArray("cases").objects().forEach { case ->
            val ids = case.getJSONArray("signals").let { values ->
                (0 until values.length()).map(values::getString).toSet()
            }
            val result = matchEduFingerprint(catalog, EduFingerprintV1.probes.filter { it.id in ids }.toSet(), false)
            val name = case.getString("name")
            assertEquals(name, case.getString("systemType"), result.primarySystem.name)
            assertEquals(name, case.optString("variant", ""), result.ranked.firstOrNull()?.variant.orEmpty())
            assertEquals(name, case.getInt("score"), result.topScore)
            assertEquals(name, case.getBoolean("canCorrect"), result.canCorrect)
            val reported = if (case.getBoolean("canCorrect")) case.getString("systemType") else "UNKNOWN"
            assertEquals(name, reported, result.systemForReport.name)
        }
    }

    @Test
    fun neusoftOnlyReportsTheRouteAndSelectorActuallyObserved() {
        val catalog = readCatalog()
        val routeId = "neusoft.neuedu.route"
        val selectorId = "neusoft.neuedu.selector"
        val route = EduFingerprintV1.probes.single { it.id == routeId && it.kind == EduSignalKind.ROUTE }
        val selector = EduFingerprintV1.probes.single { it.id == selectorId && it.kind == EduSignalKind.SELECTOR }

        val routeOnly = matchEduFingerprint(catalog, setOf(route), false)
        assertEquals(listOf(routeId), routeOnly.signals)
        assertEquals(60, routeOnly.topScore)
        assertFalse(routeOnly.canCorrect)

        val selectorOnly = matchEduFingerprint(catalog, setOf(selector), false)
        assertEquals(listOf(selectorId), selectorOnly.signals)
        assertEquals(35, selectorOnly.topScore)
        assertFalse(selectorOnly.canCorrect)

        val both = matchEduFingerprint(catalog, setOf(route, selector), false)
        assertEquals(listOf(routeId, selectorId), both.signals)
        assertEquals(95, both.topScore)
        assertTrue(both.canCorrect)

        assertTrue(EduFingerprintV1.reportSignals(listOf("neusoft.neuedu")).isEmpty())
    }

    @Test
    fun reportAllowlistCapsDeduplicatesAndOmitsArbitraryPageValues() {
        val ids = EduFingerprintV1.probes.map { it.id }
        val result = EduFingerprintV1.reportSignals(ids + ids + "synthetic-session-secret")
        assertEquals(32, result.size)
        assertEquals(result.distinct().sorted(), result)
        assertTrue(result.all { it in ids })
    }

    @Test
    fun `优先选择要求单一投影表与路由互证且无冲突强证据`() {
        val catalog = readCatalog()
        fun preferred(tableCount: Int, vararg ids: String): TimetableHtmlProvider? {
            val probes = EduFingerprintV1.probes.filter { it.id in ids }.toSet()
            val capture = SmartTimetableCapture("<table></table>", false, probes, listOf(0), tableCount)
            return preferredSmartProvider(catalog, capture, matchEduFingerprint(catalog, probes, false))
        }

        assertEquals(TimetableHtmlProvider.QIANGZHI, preferred(1, "qiangzhi.jsxsd", "qiangzhi.kbtable"))
        assertEquals(TimetableHtmlProvider.KINGOSOFT, preferred(1, "kingosoft.kbfb_classsel", "kingosoft.pagerept"))
        assertNull(preferred(1, "zf.jwglxt", "zf.xskbcx"))
        assertNull(preferred(1, "zf.jwglxt", "zf.timetable_con"))
        assertNull(preferred(1, "qiangzhi.jsxsd", "qiangzhi.kbtable", "zf.jwglxt"))
        assertNull(preferred(2, "qiangzhi.jsxsd", "qiangzhi.kbtable"))
    }

    private fun readCatalog(): EduFingerprintCatalog {
        val source = read("app/src/main/assets/edu_fingerprints.json")
        val systems = source.getJSONArray("systems").objects().map { system ->
            val code = system.getString("systemType")
            val variants = system.getJSONArray("variants").objects().map { variant ->
                val signals = variant.getJSONArray("signals").objects().map { signal ->
                    val probe = EduProbeSignal(
                        code, signal.getString("id"), EduSignalKind.valueOf(signal.getString("kind").uppercase()),
                        signal.getString("value"),
                    )
                    EduFingerprintSignal(probe, signal.getInt("weight"), signal.getBoolean("strong"))
                }
                EduFingerprintVariant(variant.getString("id"), variant.getBoolean("isModified"), signals)
            }
            EduFingerprintSystem(SchoolSystemType.valueOf(code), system.getString("displayName"), system.getBoolean("isThreeMajor"), null, variants)
        }
        return EduFingerprintCatalog(source.getInt("revision"), Instant.parse(source.getString("expiresAt")), systems, emptyList())
    }

    private fun JSONArray.objects() = (0 until length()).map(::getJSONObject)

    private fun read(path: String): JSONObject = JSONObject(
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, path) }.first { it.isFile }.readText(),
    )
}
