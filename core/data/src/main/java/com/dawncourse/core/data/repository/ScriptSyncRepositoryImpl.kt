package com.dawncourse.core.data.repository

import android.content.Context
import com.dawncourse.core.domain.repository.ScriptSyncRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 启迪同步只使用 APK 里的登录、导航和课表脚本。 */
class ScriptSyncRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
) : ScriptSyncRepository {
    override suspend fun getScript(scriptName: String, category: String): String = withContext(Dispatchers.IO) {
        if (category !in ASSET_DIRECTORIES || !SCRIPT_FILE_NAME.matches(scriptName)) return@withContext ""
        try {
            context.assets.open("$category/$scriptName").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: FileNotFoundException) {
            ""
        }
    }

    private companion object {
        val ASSET_DIRECTORIES = setOf("js", "parsers", "runtime")
        val SCRIPT_FILE_NAME = Regex("[A-Za-z0-9_-]+\\.js")
    }
}
