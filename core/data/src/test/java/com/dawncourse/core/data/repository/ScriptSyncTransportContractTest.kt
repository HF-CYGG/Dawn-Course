package com.dawncourse.core.data.repository

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptSyncTransportContractTest {
    @Test
    fun `脚本仓库只读取 APK 资产`() {
        val path = "src/main/java/com/dawncourse/core/data/repository/ScriptSyncRepositoryImpl.kt"
        val source = (File(path).takeIf(File::isFile) ?: File("core/data/$path")).readText()
        assertTrue(source.contains("context.assets.open("))
        assertTrue(source.contains("SCRIPT_FILE_NAME.matches(scriptName)"))
        for (blocked in listOf("okhttp", "newCall(", "SharedPreferences", "cacheDir", "filesDir", "reportScript")) {
            assertFalse(source.contains(blocked))
        }
    }
}
