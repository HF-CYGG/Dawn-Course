package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SchoolDirectoryChoiceTest {
    private val trial = SchoolCatalogAdapter(
        id = "s-campus-trial", schoolId = "s", name = "合成入口", studentType = "undergraduate",
        campus = "合成甲校区", provider = "qiangzhi", loginUrl = "https://edu.example.org/",
        loginOrigins = listOf("https://edu.example.org"), captureOrigins = listOf("https://edu.example.org"),
        capturePathPrefixes = listOf("/schedule"), mode = SchoolCatalogMode.WEB,
        status = SchoolCatalogStatus.TRIAL, evidenceUrl = null, entryCheckedOn = null, parserCheckedOn = null,
    )

    @Test
    fun pendingAndUnavailableRowsAreVisibleWithTheirActualPermission() {
        val pending = trial.copy(status = SchoolCatalogStatus.PENDING)
        val unavailable = trial.copy(status = SchoolCatalogStatus.UNAVAILABLE)
        assertTrue(canOpenSchoolAdapter(trial, 2))
        assertTrue(canOpenSchoolAdapter(pending, 1))
        assertFalse(canOpenSchoolAdapter(pending, 2))
        assertFalse(canOpenSchoolAdapter(unavailable, 2))
        assertFalse(canOpenSchoolAdapter(trial.copy(captureOrigins = emptyList()), 2))
        assertEquals("待验证", schoolAdapterStatus(pending.status))
        assertEquals("可试用 · 未实测", schoolAdapterStatus(trial.status))
        assertEquals("已实测", schoolAdapterStatus(SchoolCatalogStatus.VERIFIED))
        assertEquals("不可用", schoolAdapterStatus(unavailable.status))
    }

    @Test
    fun fileChoiceRequiresASupportedLocalProvider() {
        val file = trial.copy(mode = SchoolCatalogMode.FILE, loginUrl = null, loginOrigins = emptyList(),
            captureOrigins = emptyList(), capturePathPrefixes = emptyList())
        assertTrue(canImportSchoolFile(file))
        assertFalse(canOpenSchoolAdapter(file, 2))
        assertFalse(canImportSchoolFile(file.copy(provider = "other")))
        assertFalse(canImportSchoolFile(file.copy(status = SchoolCatalogStatus.PENDING)))
    }
}
