/**
 * 文件说明：验证云端解析失败后的用户提示策略。
 * 重点保证 cloud_empty_result 这类“服务端暂未产出结果”的情况只提示稍后重试，不直接向用户报错。
 */
package com.dawncourse.feature.import_module

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudParseUiPolicyTest {

    @Test
    fun `cloud_empty_result 应提示稍后重试且不视为报错`() {
        val presentation = buildCloudParseFailurePresentation("cloud_empty_result")

        assertEquals("云端已接收数据，暂未生成解析结果，请过一段时间重试", presentation.userMessage)
        assertEquals("等待稍后重试", presentation.currentStep)
        assertTrue(presentation.isRetryable)
        assertFalse(presentation.shouldReportError)
    }

    @Test
    fun `普通云端失败仍保持错误提示`() {
        val presentation = buildCloudParseFailurePresentation("cloud_failed")

        assertEquals("云端解析失败：cloud_failed", presentation.userMessage)
        assertEquals("云端解析失败", presentation.currentStep)
        assertFalse(presentation.isRetryable)
        assertTrue(presentation.shouldReportError)
    }

    @Test
    fun `启迪从已格式化的导入状态保留空结果的重试分类`() {
        val parsing = ImportUiState(
            isLoading = true,
            parsePipelineStage = ParsePipelineStage.CLOUD_PARSING,
            parseFailureType = "parser_empty",
        )
        val expected = buildCloudParseFailurePresentation("cloud_empty_result")
        val finished = parsing.finishCloudParseFailure("cloud_empty_result", "synthetic-task")

        assertFalse(finished.isLoading)
        assertEquals(ParsePipelineStage.CLOUD_FAILED, finished.parsePipelineStage)
        assertEquals("cloud_empty_result", finished.parseFailureType)
        assertEquals("synthetic-task", finished.latestLlmTaskId)
        assertEquals(expected.userMessage, finished.resultText)
        assertEquals(expected, finished.qidiCloudFailurePresentation())

        val diagnostic = "synthetic_external_failure"
        val rejected = finished.finishCloudParseFailure(diagnostic, "synthetic-next-task")
        val expectedFailure = buildCloudParseFailurePresentation(diagnostic)
        assertEquals(expectedFailure.userMessage, rejected.resultText)
        assertEquals(expectedFailure, rejected.qidiCloudFailurePresentation())
    }

    @Test
    fun `含课表提示的页面没有可上传表格时结束加载`() {
        val projection = buildSanitizedDiagnosticExport("<p>请进入个人课程表</p>")
        assertTrue(projection.isBlank())
        val state = ImportUiState(
            isLoading = true,
            parsePipelineStage = ParsePipelineStage.LOCAL_PARSING,
            llmConsentPreview = "上次合成预览",
        ).finishWithoutCloudProjection("parser_empty", projectionFailed = false)
        assertFalse(state.isLoading)
        assertFalse(state.showLlmConsentDialog)
        assertEquals(ParsePipelineStage.CLOUD_FAILED, state.parsePipelineStage)
        assertEquals("", state.llmConsentPreview)
        assertTrue(state.resultText.contains("没有可供云端解析的可见课表"))
    }
}
