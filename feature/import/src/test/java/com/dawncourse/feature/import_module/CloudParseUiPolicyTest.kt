/**
 * 文件说明：验证云端解析失败后的用户提示策略。
 * 重点保证 cloud_empty_result 这类“服务端暂未产出结果”的情况只提示稍后重试，不直接向用户报错。
 */
package com.dawncourse.feature.import_module

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudParseUiPolicyTest {

    @Test
    fun syntheticExamplesUseOnlyFixedFields() {
        val table = syntheticImportExample(ImportExampleFormat.TABLE)
        assertTrue(table.startsWith("<table>"))
        assertTrue(table.contains("<td>示例课程甲</td>"))
        assertFalse(table.contains("https://"))
        assertFalse(table.contains("<script"))
        val course = JSONObject(syntheticImportExample(ImportExampleFormat.JSON))
            .getJSONArray("courses").getJSONObject(0)
        assertEquals("示例课程甲", course.getString("name"))
        assertEquals(setOf("name", "teacher", "location", "dayOfWeek", "startSection", "duration", "startWeek", "endWeek"),
            course.keys().asSequence().toSet())
    }
}
