package com.dawncourse.feature.organization

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import com.dawncourse.core.domain.organization.OrganizationGrant
import com.dawncourse.core.domain.organization.OrganizationId
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 同一组织和课表作用域内的民用日期草稿。 */
internal data class OrganizationGrantDates(val first: LocalDate, val last: LocalDate)

/** 路由持有的日期草稿与预检关联。组织或本地课表来源改变时创建新的编辑器。 */
internal class OrganizationGrantEditor(
    private val organization: OrganizationId,
    val source: OrganizationLocalSource,
    private val dates: MutableState<OrganizationGrantDates>,
) {
    val first: LocalDate get() = dates.value.first
    val last: LocalDate get() = dates.value.last
    var pending by mutableStateOf<PreviewRequest?>(null)
        private set
    private var matchedPreview by mutableStateOf<OrganizationGrant?>(null, referentialEqualityPolicy())

    val rangeValid: Boolean
        get() = last >= first && ChronoUnit.DAYS.between(first, last) < 31

    /** 每次请求拥有独立身份，日期改回原值也不能恢复已经作废的请求。 */
    class PreviewRequest(
        val first: LocalDate,
        val last: LocalDate,
        val version: Int,
        val previous: OrganizationGrant?,
    )

    /** 变更日期立即作废预检，调用方同步清理 ViewModel 中的旧结果。 */
    fun changeDates(first: LocalDate, last: LocalDate): Boolean {
        if (first == this.first && last == this.last) return false
        dates.value = OrganizationGrantDates(first, last)
        pending = null
        matchedPreview = null
        return true
    }

    fun canPreview(state: OrganizationScreenState): Boolean =
        acceptsWorkspace(state) && !state.busy && !state.canRetry &&
            state.availability != null && pending == null && rangeValid

    /** 先绑定实际请求日期，再清除旧预览并调用 ViewModel 的串行预检。 */
    fun beginPreview(state: OrganizationScreenState): PreviewRequest? {
        if (!canPreview(state)) return null
        val version = state.availability?.version ?: return null
        matchedPreview = null
        return PreviewRequest(first, last, version, state.grantPreview).also { pending = it }
    }

    /** 按请求来源接受结果。覆盖范围由课表快照时区计算，此处不按设备时区反推。 */
    fun completePreview(request: PreviewRequest, state: OrganizationScreenState) {
        if (pending !== request || state.busy) return
        pending = null
        matchedPreview = state.grantPreview?.takeIf {
            it !== request.previous && it.version == request.version &&
                state.availability?.version == request.version && acceptsWorkspace(state)
        }
    }

    /** 只展示当前请求产生且仍由 ViewModel 持有的结果。 */
    fun visiblePreview(state: OrganizationScreenState, now: Instant): OrganizationGrant? = matchedPreview?.takeIf {
        it === state.grantPreview && it.version == state.availability?.version &&
            now < it.expiresAt && acceptsWorkspace(state)
    }

    /** 点击时再次比对实际提交对象，避免在上一帧的确认按钮上提交另一个结果。 */
    fun canConfirm(shown: OrganizationGrant, state: OrganizationScreenState, now: Instant): Boolean =
        !state.busy && !state.canRetry && visiblePreview(state, now) === shown

    private fun acceptsWorkspace(state: OrganizationScreenState): Boolean =
        state.selected?.let { it.id == organization && it.role.canShareAvailability } == true
}
