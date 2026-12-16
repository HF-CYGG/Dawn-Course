package com.dawncourse.feature.import_module

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogSchool
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 在设备上验证 Android ICU 的分组、拼音排序和目录搜索。 */
@RunWith(AndroidJUnit4::class)
class SchoolDirectoryPresentationTest {
    @Test
    fun pinyinGroupsAndStableIds() {
        val schools = listOf(
            SchoolCatalogSchool("chuxiong", "楚雄师范学院", emptyList()),
            SchoolCatalogSchool("chongqing", "重庆大学", emptyList()),
            SchoolCatalogSchool("beijing", "北京大学", emptyList()),
            SchoolCatalogSchool("anqing", "安庆师范大学", emptyList()),
            SchoolCatalogSchool("anhui-2", "安徽大学", emptyList()),
            SchoolCatalogSchool("anhui-1", "安徽大学", emptyList()),
            SchoolCatalogSchool("chengdu", "成都大学", emptyList()),
            SchoolCatalogSchool("number", "123 学院", emptyList()),
            SchoolCatalogSchool("unknown", "Ω 学院", emptyList()),
        )
        val groups = groupDirectorySchools(schools)
        assertEquals(listOf("A", "B", "C", "#"), groups.map { it.letter })
        assertEquals(listOf("anhui-1", "anhui-2", "anqing"), groups[0].schools.map { it.id })
        assertEquals(listOf("成都大学", "重庆大学", "楚雄师范学院"), groups[2].schools.map { it.name })
        assertEquals(setOf("number", "unknown"), groups[3].schools.map { it.id }.toSet())
    }

    /** 搜索前后都显示 A、B，但 A 组少一所时 B 必须跳到新标题位置。 */
    @Test
    fun searchUpdatesHeaderIndexWithoutChangingLetters() {
        val catalog = SchoolCatalogSnapshot(
            version = 1,
            revision = 1,
            schools = listOf(
                SchoolCatalogSchool("anqing", "安庆师范大学", emptyList()),
                SchoolCatalogSchool("anhui", "安徽大学", listOf("目标学校")),
                SchoolCatalogSchool("beijing", "北京大学", listOf("目标学校")),
            ),
            adapters = emptyList(),
            source = SchoolCatalogSource.BUNDLED,
        )
        val before = groupDirectorySchools(searchDirectorySchools(catalog, ""))
        val after = groupDirectorySchools(searchDirectorySchools(catalog, "目标学校"))
        assertEquals(listOf("A", "B"), before.map { it.letter })
        assertEquals(before.map { it.letter }, after.map { it.letter })
        assertEquals(mapOf("A" to 0, "B" to 3), directoryGroupHeaderIndices(before))
        assertEquals(mapOf("A" to 0, "B" to 2), directoryGroupHeaderIndices(after))
    }

    @Test
    fun searchMatchesNameAliasAndEntryUrl() {
        val school = SchoolCatalogSchool("s", "重庆大学", listOf("重大"))
        val adapter = SchoolCatalogAdapter(
            id = "entry", schoolId = "s", name = "入口", studentType = "undergraduate",
            campus = null, provider = "ZF", loginUrl = "https://example.edu/login",
            loginOrigins = emptyList(), captureOrigins = emptyList(), capturePathPrefixes = emptyList(),
            mode = SchoolCatalogMode.WEB, status = SchoolCatalogStatus.TRIAL,
            evidenceUrl = null, entryCheckedOn = null, parserCheckedOn = null,
        )
        val catalog = SchoolCatalogSnapshot(1, 1, listOf(school), listOf(adapter), SchoolCatalogSource.BUNDLED)
        listOf("重庆", "重大", "EXAMPLE.EDU", "重大 login").forEach { query ->
            assertEquals(listOf("s"), searchDirectorySchools(catalog, query).map { it.id })
        }
        assertEquals(emptyList<SchoolCatalogSchool>(), searchDirectorySchools(catalog, "不存在"))
    }
}
