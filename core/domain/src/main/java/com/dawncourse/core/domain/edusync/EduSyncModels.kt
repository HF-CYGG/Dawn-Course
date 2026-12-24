package com.dawncourse.core.domain.edusync

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SyncProviderType

/** 能力按授权入口分类。现有前台入口可登记 L1，生产后台能力须独立验收。 */
enum class EduSyncCapability { L0, L1, L2, L3, L4 }

/** 真实运行阶段、审查和失败结果分别持久化。 */
enum class EduSyncState {
    IDLE, QUEUED, FETCHING, PARSING, VALIDATING, DIFFING, COMMITTING, NOTIFYING, SUCCESS,
    NO_CHANGES, NEEDS_AUTHENTICATION, NEEDS_CAMPUS_NETWORK, PARSE_FAILED, VALIDATION_FAILED,
    CONFLICT_PENDING, NETWORK_FAILED, RETRY_SCHEDULED, CANCELED,
}

enum class EduSyncMode { FOREGROUND, BACKGROUND }

/** 已关闭任务的原因，和实际运行阶段独立记录。 */
enum class EduSyncInvalidation { AUTHORIZATION_CHANGED, TARGET_CHANGED, REVIEW_EXPIRED }

/** 审阅已失效。用户可以关闭，也可以按当前授权和课表重新检查。 */
class EduSyncReviewExpiredException : IllegalStateException("教务审阅已过期，请重新检查或关闭")

/** UI、Worker 与前台授权入口共用的业务作用域。 */
data class EduSyncTarget(val scope: ScheduleScope, val sourceBindingId: String)

/** 入队后固定绑定、凭据代际和数据恢复代际。 */
data class EduSyncLease(
    val target: EduSyncTarget,
    val provider: SyncProviderType,
    val credentialGeneration: String?,
    val restoreEpoch: String,
    val revision: ScopeRevision,
    val remoteTermKey: String,
)

/** 教务稳定键由课程和排课两个组成部分共同确定。 */
data class EduSyncRemoteKey(val remoteCourseId: String, val remoteScheduleId: String)

/** 缺乏两个稳定键的前台结果进入人工审查。 */
data class EduSyncRemoteCourse(val key: EduSyncRemoteKey?, val course: Course)

/** 适配器在受信授权路径内验证响应后，提交仅包含证据结果与课表字段的载荷。 */
data class EduSyncRemoteSnapshot(
    val target: EduSyncTarget,
    val remoteTermKey: String,
    val authenticated: Boolean,
    val tlsVerified: Boolean,
    val sourceVerified: Boolean,
    val complete: Boolean,
    val confirmedEmpty: Boolean,
    val payloadSha256: String,
    val rows: List<EduSyncRemoteCourse>,
)

/** 只跟踪有明确来源关联的基线。没有记录的本地课程属于 LEGACY_UNKNOWN。 */
data class EduSyncBaseline(val key: EduSyncRemoteKey, val localId: Long?, val remote: Course)

enum class EduSyncChangeKind { ADD, UPDATE, REMOVE, CONFLICT, LEGACY_UNKNOWN }
enum class EduSyncReviewDecision { ADOPT_REMOTE, KEEP_LOCAL }
enum class EduSyncRisk { CONFIRMED_EMPTY, LARGE_REMOVAL, MANUAL_MATCH, LOCAL_CHANGES }

/** 教务可以管理的字段，日期例外和本地附加信息独立保留。 */
enum class EduSyncField { NAME, TEACHER, LOCATION, DAY, START_SECTION, DURATION, START_WEEK, END_WEEK, WEEK_TYPE }

/** 两种审阅结果都合入无冲突的教务字段，只对冲突字段采取所选策略。 */
data class EduSyncCourseUpdate(
    val keepLocal: Course,
    val adoptRemote: Course,
    val conflicts: Set<EduSyncField>,
    val protectedFields: Set<EduSyncField>,
)

/** ID 足够在同一份审阅中定位一项差异，不携带任何认证参数。 */
data class EduSyncChange(
    val id: String,
    val kind: EduSyncChangeKind,
    val key: EduSyncRemoteKey?,
    val before: Course?,
    val after: Course?,
    val requiresDecision: Boolean,
    val canAdoptRemote: Boolean,
    val update: EduSyncCourseUpdate? = null,
)

data class EduSyncReview(val runId: String, val risks: Set<EduSyncRisk>, val changes: List<EduSyncChange>)

/** 每次执行的持久历史，区分提交、通知与需要用户决策的状态。 */
data class EduSyncRun(
    val id: String,
    val lease: EduSyncLease,
    val mode: EduSyncMode,
    val state: EduSyncState,
    val createdAt: Long,
    val updatedAt: Long,
    val appliedCount: Int = 0,
    val reviewCount: Int = 0,
    val committedRevision: ScopeRevision? = null,
    val invalidation: EduSyncInvalidation? = null,
)
