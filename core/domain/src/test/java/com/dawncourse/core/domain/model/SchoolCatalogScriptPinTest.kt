package com.dawncourse.core.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SchoolCatalogScriptPinTest {
    @Test
    fun `脚本候选同时约束学校版本摘要及启停`() {
        val pin = SchoolCatalogScriptPin("parser/parsers/demo.js/school/school:zf:示例", "rel_001", "a".repeat(64))
        val adapter = SchoolCatalogAdapter(
            id = "sample-web", schoolId = "sample", name = "学校课表", studentType = "undergraduate",
            campus = null, provider = "zhengfang", loginUrl = "https://school.example.edu",
            loginOrigins = listOf("https://school.example.edu"), captureOrigins = listOf("https://school.example.edu"),
            capturePathPrefixes = emptyList(), mode = SchoolCatalogMode.WEB, status = SchoolCatalogStatus.TRIAL,
            evidenceUrl = null, entryCheckedOn = null, parserCheckedOn = null,
            scriptPin = pin, scriptSchoolId = "school:zf:示例",
        )
        val candidate = RemoteScriptDescriptor(
            scriptId = "script_001", targetType = "parser", category = "parsers", name = "demo.js", version = 1,
            releaseId = pin.releaseId, releaseStage = "active", channel = "stable", url = "", metaUrl = "",
            sha256 = pin.sha256, signature = "test", alg = "rsa-sha256", priority = 0,
            schoolSystemTypes = listOf("ZF"), schoolIds = listOf("school:zf:示例"), rolloutPercent = 100,
            killSwitch = false, minAppVersionCode = 1, maxAppVersionCode = null,
            parserApiVersion = 1, runnerContractVersion = 1, schoolBindingId = null, selectionPolicy = "auto",
            dependencies = emptyList(), changelog = "", scriptKey = pin.scriptKey, scopeKind = "school",
            scopeId = "school:zf:示例", schoolSystemType = "ZF",
        )
        assertTrue(adapter.matchesScriptPin(candidate))
        assertFalse(adapter.matchesScriptPin(candidate.copy(scopeId = "school:zf:其他")))
        assertFalse(adapter.matchesScriptPin(candidate.copy(scopeKind = "global")))
        assertFalse(adapter.matchesScriptPin(candidate.copy(killSwitch = true)))
        assertFalse(adapter.matchesScriptPin(candidate.copy(releaseId = "rel_002")))
        assertFalse(adapter.matchesScriptPin(candidate.copy(sha256 = "b".repeat(64))))
        assertFalse(adapter.matchesScriptPin(candidate.copy(schoolSystemType = "QIANGZHI")))
        assertFalse(adapter.copy(scriptPin = null).matchesScriptPin(candidate))
        assertFalse(adapter.copy(status = SchoolCatalogStatus.UNAVAILABLE).matchesScriptPin(candidate))
    }
}
