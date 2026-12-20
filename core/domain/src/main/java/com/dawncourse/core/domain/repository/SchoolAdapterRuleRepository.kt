package com.dawncourse.core.domain.repository

/** 提供已核验的课表字段调整规则。登录、采集和适配器身份仍由 APK 校验。 */
interface SchoolAdapterRuleRepository {
    /**
     * 判断受信的本地适配器是否需交换已解析课程的教师和地点。无当前可信规则时返回 `false`。
     *
     * @param adapterId 调用方已校验身份与当前页面作用域的 APK 适配器 ID。
     */
    suspend fun shouldSwapTeacherAndLocation(adapterId: String): Boolean
}
