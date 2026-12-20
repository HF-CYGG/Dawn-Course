package com.dawncourse.feature.settings

import com.dawncourse.core.domain.model.LocalBackupPreview
import com.dawncourse.core.domain.model.WebDavBackup
import com.dawncourse.core.domain.model.WebDavBackupCatalog
import com.dawncourse.core.domain.model.WebDavBackupEntry
import com.dawncourse.core.domain.model.WebDavBackupSource
import com.dawncourse.core.domain.model.WebDavRestoreRevision
import com.dawncourse.core.domain.model.WebDavSyncResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavSnapshotSelectionTest {
    @Test
    fun latestUsesVerifiedGetEvenWhenHeadOnlyListedAnOlderVersion() {
        val older = WebDavBackupEntry(WebDavBackupSource.Version(4), "backup_v4.json", 50)
        val catalog = WebDavBackupCatalog(true, listOf(older))
        val latest = SettingsWebDavPreview(WebDavBackupSource.Latest, verifiedResult(5, 20)).verifiedLatestEntry()

        assertEquals(WebDavBackupEntry(WebDavBackupSource.Version(5), "backup_v5.json", 20), latest)
        assertEquals(listOf(older), catalog.explicitCandidates(latest))
    }

    @Test
    fun latestUsesTheVerifiedFallbackEvenWhenTheCatalogListsANewerCandidate() {
        val newer = WebDavBackupEntry(WebDavBackupSource.Version(5), "backup_v5.json", 50)
        val older = WebDavBackupEntry(WebDavBackupSource.Version(4), "backup_v4.json", 40)
        val catalog = WebDavBackupCatalog(true, listOf(newer, older))
        val latest = SettingsWebDavPreview(WebDavBackupSource.Latest, verifiedResult(4, 20)).verifiedLatestEntry()

        assertEquals(older.copy(lastModifiedMillis = 20), latest)
        assertEquals(listOf(newer), catalog.explicitCandidates(latest))
    }

    @Test
    fun unverifiedLatestLeavesTheGenericEntryAndKeepsAllExplicitCandidates() {
        val version = WebDavBackupSource.Version(4)
        val result = verifiedResult(4, 20)
        val listed = WebDavBackupEntry(version, "backup_v4.json", 50)
        val catalog = WebDavBackupCatalog(true, listOf(listed))
        val failed = SettingsWebDavPreview(WebDavBackupSource.Latest, result.copy(success = false)).verifiedLatestEntry()

        assertNull(failed)
        assertEquals(listOf(listed), catalog.explicitCandidates(failed))
        assertNull(SettingsWebDavPreview(version, result).verifiedLatestEntry())
        assertNull(SettingsWebDavPreview(WebDavBackupSource.Latest, result.copy(restoreRevision = null)).verifiedLatestEntry())
        assertNull(SettingsWebDavPreview(WebDavBackupSource.Latest, result.copy(preview = null)).verifiedLatestEntry())
    }

    @Test
    fun latestAcceptsOnlyResolvedRegularVersions() {
        val latest = WebDavBackupSource.Latest
        assertTrue(latest.acceptsResolvedSource(WebDavBackupSource.Version(WebDavBackup.CURRENT_VERSION)))
        assertTrue(latest.acceptsResolvedSource(WebDavBackupSource.Version(1)))
        assertFalse(latest.acceptsResolvedSource(WebDavBackupSource.Version(WebDavBackup.CURRENT_VERSION + 1)))
        assertFalse(latest.acceptsResolvedSource(WebDavBackupSource.History("a".repeat(64))))
        assertFalse(latest.acceptsResolvedSource(latest))
    }

    @Test
    fun anExplicitRequestAcceptsOnlyItsOwnVersionOrHistoryId() {
        val selectedVersion = WebDavBackupSource.Version(1)
        val selectedHistory = WebDavBackupSource.History("a".repeat(64))
        assertTrue(selectedVersion.acceptsResolvedSource(WebDavBackupSource.Version(1)))
        assertTrue(selectedHistory.acceptsResolvedSource(WebDavBackupSource.History("a".repeat(64))))
        assertFalse(selectedVersion.acceptsResolvedSource(WebDavBackupSource.Version(2)))
        assertFalse(selectedHistory.acceptsResolvedSource(WebDavBackupSource.History("b".repeat(64))))
        assertFalse(selectedHistory.acceptsResolvedSource(selectedVersion))
    }

    private fun verifiedResult(version: Int, exportTime: Long) = WebDavSyncResult(
        success = true,
        message = "",
        // 目录和预览可能各有时间，已验证行始终展示同一份内容的导出时间。
        remoteLastModified = exportTime + 100,
        preview = LocalBackupPreview(version, exportTime, "", emptyList(), 0, 0, fileName = "backup_v$version.json"),
        restoreRevision = WebDavRestoreRevision(WebDavBackupSource.Version(version), "a".repeat(64)),
    )
}
