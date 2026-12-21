package com.dawncourse.feature.update

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateDisplayTextTest {
    /** 发布头与主按钮按实际选中的构建包显示尺寸，未知尺寸仍保持未知。 */
    @Test
    fun displaysSelectedAbiSizeAndOmitsUnknownSize() {
        val mb = 1024L * 1024L
        val sha = "a".repeat(64)
        val url = "https://updates.example.com/dawn.apk"
        val packageForArm64 = UpdateAbiPackage(sha, 11L * mb, listOf(UpdateMirror(url = url)))
        val info = UpdateInfo(
            versionCode = 200,
            versionName = "2.0.0.01_beta_2",
            title = null,
            content = null,
            downloadUrl = url,
            releaseDate = null,
            sha256 = sha,
            fileSize = 17L * mb,
            abiPackages = mapOf("arm64-v8a" to packageForArm64),
        )
        assertEquals(11L * mb, info.updateDisplayPackageSize(listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals(17L * mb, info.updateDisplayPackageSize(listOf("armeabi-v7a")))
        assertNull(info.copy(fileSize = 0L).updateDisplayPackageSize(emptyList()))
        assertNull(
            info.copy(abiPackages = mapOf("arm64-v8a" to packageForArm64.copy(fileSize = 0L)))
                .updateDisplayPackageSize(listOf("arm64-v8a")),
        )
    }

    /** 拒绝旧关闭请求时保留失败结果；兼容入口只执行传入的旧回调一次。 */
    @Test
    fun rejectedCloseDoesNotFallBackToLegacyAction() {
        var legacyCalls = 0
        val pending = updateSheetCloseCallback(
            UpdateSheetCloseAction.Skip,
            onCloseAction = { action ->
                assertEquals(UpdateSheetCloseAction.Skip, action)
                false
            },
            legacy = { legacyCalls++ },
        )
        assertFalse(pending())
        assertEquals(0, legacyCalls)
        assertTrue(updateSheetCloseCallback(UpdateSheetCloseAction.Dismiss, null) { legacyCalls++ }.invoke())
        assertEquals(1, legacyCalls)
    }

    /** 公用窗口保存点击时的关闭回调，只有业务返回 true 才锁定并登记返焦。 */
    @Test
    fun updateSheetKeepsRejectedWindowInteractive() {
        val path = "core/ui/src/main/java/com/dawncourse/core/ui/feedback/DawnUpdateSheet.kt"
        val sourceFile = generateSequence(File(".").canonicalFile) { it.parentFile }
            .map { it.resolve(path) }
            .first { it.isFile }
        val source = sourceFile.readText()
        assertTrue(source.contains("val dismiss = { close(latestDismiss) }"))
        assertTrue(source.contains("pendingClose = action"))
        assertTrue(source.contains("targetValue = if (closing) 0f else 1f"))
        val settlement = Regex(
            """if \(latestCanDismiss && action\(\)\) \{\s*delivered = true\s*returnFocus\(\)\s*\} else \{\s*restoreAfterRejectedClose\(\)""",
        )
        assertTrue(settlement.containsMatchIn(source))
        val restore = source.substringAfter("fun restoreAfterRejectedClose()").substringBefore("DisposableEffect")
        assertTrue(restore.contains("pendingClose = null"))
        assertTrue(restore.contains("closingChanged?.invoke(false)"))
    }

    /** Dawn Beta 用短标题，并保留其他通道、补丁号和构建元数据。 */
    @Test
    fun shortensOnlyDawnBetaVersions() {
        assertEquals("2.0 Beta 2", formatUpdateShortVersion("2.0.0.01_beta_2"))
        assertEquals("2.0 Beta 1", formatUpdateShortVersion("v2.0.0.00_beta_1"))
        assertEquals("2.0 Beta 2", formatUpdateShortVersion("2.0.0.00_beta.2"))
        assertEquals("2.1.3+15", formatUpdateShortVersion("2.1.3+15"))
        assertEquals("2.2.0-rc.1", formatUpdateShortVersion("2.2.0-rc.1"))
    }

    /** 保留现有服务端编号样式、通用正文与内联强调。 */
    @Test
    fun recognizesNumberedAndPlainReleaseNotesWithoutLosingText() {
        val notes = parseUpdateNotes(
            "版本说明\r\n\r\n1. 修复：**下载**断开\r\n- Feat: 支持后台下载\n- imp 性能改进\n2. 安全：说明",
        )
        assertEquals(
            listOf(
                UpdateNote(UpdateNoteKind.UPDATE, "版本说明"),
                UpdateNote(UpdateNoteKind.FIX, "**下载**断开"),
                UpdateNote(UpdateNoteKind.FEATURE, "支持后台下载"),
                UpdateNote(UpdateNoteKind.IMPROVEMENT, "性能改进"),
                UpdateNote(UpdateNoteKind.UPDATE, "安全：说明"),
            ),
            notes,
        )
    }
}
