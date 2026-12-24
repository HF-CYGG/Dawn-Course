package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.feature.import_module.catalog.remoteAuthorizationLoss
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    @Test
    fun `撤回或换包关闭当前远程浏览器并重新打开选校`() {
        val ref = SchoolCatalogParserRef(15, "a".repeat(64), SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON)
        val remote = trial.copy(requiredStaticParser = ref)
        val catalog = SchoolCatalogSnapshot(2, 15, emptyList(), listOf(trial, remote.copy(id = "remote")), SchoolCatalogSource.SIGNED_CACHE)
        val selected = catalog.adapters.last()
        val active = ImportUiState(
            step = ImportStep.WebView, webUrl = selected.loginUrl.orEmpty(), webSchoolAdapter = selected,
            schoolCatalog = catalog, isLoading = true,
        )
        val intact = active.withRefreshedSchoolDirectory(Result.success(catalog), emptyList())
        assertEquals(ImportStep.WebView, intact.step)
        assertEquals(selected, intact.webSchoolAdapter)
        assertTrue(intact.isLoading)
        assertFalse(intact.reopenSchoolDirectory)

        val revoked = catalog.copy(adapters = listOf(trial))
        val replaced = catalog.copy(adapters = listOf(trial, selected.copy(requiredStaticParser = ref.copy(revision = 16))))
        for (next in listOf(Result.success(revoked), Result.success(replaced), Result.failure(IllegalStateException()))) {
            val closed = active.withRefreshedSchoolDirectory(next, emptyList())
            assertEquals(ImportStep.Input, closed.step)
            assertNull(closed.webSchoolAdapter)
            assertEquals("", closed.webUrl)
            assertFalse(closed.isLoading)
            assertTrue(closed.reopenSchoolDirectory)
            assertTrue(closed.resultText.contains("重新选择学校"))
        }
        val bundled = active.copy(webSchoolAdapter = trial)
            .withRefreshedSchoolDirectory(Result.success(revoked), emptyList())
        assertEquals(ImportStep.WebView, bundled.step)
        assertEquals(trial, bundled.webSchoolAdapter)
        assertFalse(bundled.reopenSchoolDirectory)
    }

    @Test
    fun `提取发现目录失权才要求同一浏览器重新选校`() {
        val ref = SchoolCatalogParserRef(15, "a".repeat(64), SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON)
        val remote = trial.copy(id = "remote-school", requiredStaticParser = ref)
        val catalog = SchoolCatalogSnapshot(2, 15, emptyList(), listOf(trial, remote), SchoolCatalogSource.SIGNED_CACHE)
        val active = ImportUiState(
            step = ImportStep.WebView, webSchoolAdapter = remote, webUrl = remote.loginUrl.orEmpty(), schoolCatalog = catalog,
        )
        // 课表或脚本对象不可读时，目录依然授权，不应退出当前页面。
        assertNull(catalog.remoteAuthorizationLoss(remote))
        assertSame(active, active.closeRevokedSchoolSession(remote, catalog, ownsSession = true))

        val latest = catalog.copy(adapters = listOf(trial))
        val loss = requireNotNull(latest.remoteAuthorizationLoss(remote))
        val closed = active.closeRevokedSchoolSession(remote, loss.latest, ownsSession = true)
        assertEquals(ImportStep.Input, closed.step)
        assertEquals(latest, closed.schoolCatalog)
        assertNull(closed.webSchoolAdapter)
        assertTrue(closed.reopenSchoolDirectory)

        val reopened = active.copy(webUrl = "https://edu.example.org/schedule")
        assertSame(reopened, reopened.closeRevokedSchoolSession(remote, loss.latest, ownsSession = false))
        val switched = active.copy(webSchoolAdapter = trial)
        assertSame(switched, switched.closeRevokedSchoolSession(remote, loss.latest, ownsSession = true))
        assertNull(latest.copy(adapters = emptyList()).remoteAuthorizationLoss(trial))
    }
}
