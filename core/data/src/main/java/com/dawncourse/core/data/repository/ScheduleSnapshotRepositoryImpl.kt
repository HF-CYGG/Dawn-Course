package com.dawncourse.core.data.repository

import androidx.room.withTransaction
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.entity.ScheduleChangeEntity
import com.dawncourse.core.data.local.entity.ScheduleChangeReceiptEntity
import com.dawncourse.core.data.local.entity.toDomain
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.PendingScheduleChange
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.repository.ScheduleOutboxRepository
import com.dawncourse.core.domain.repository.ScheduleRevisionClaim
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import com.dawncourse.core.domain.util.runSuspendCatching
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import javax.inject.Inject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** 统一业务门禁，使读取、确认与备份恢复或导入补偿串行。 */
class ScheduleSnapshotRepositoryImpl @Inject constructor(
    private val database: AppDatabase,
    private val mutationGate: OperationalDataMutationGate,
    private val resolveOccurrences: ResolveCourseOccurrencesUseCase,
    private val settingsRepository: SettingsRepositoryImpl,
) : ScheduleSnapshotRepository, ScheduleOutboxRepository {
    override suspend fun readSnapshot(
        scope: ScheduleScope,
        firstDate: LocalDate,
        lastDate: LocalDate,
        deviceZoneId: ZoneId,
        fallbackSectionTimes: List<SectionTime>,
    ): Result<ScheduleSnapshot> = runSuspendCatching {
        require(firstDate <= lastDate) { "快照日期区间倒置" }
        val fallback = fallbackSectionTimes.readOnlyCopy()
        val stored = mutationGate.withProfileMutation {
            database.withTransaction {
                val semester = database.semesterDao().getSemesterById(scope.semesterId)
                val owner = semester?.let { database.timetableProfileDao().getProfileById(it.profileId) }
                require(semester != null && owner?.uuid == scope.profileUuid) { "目标学期不属于指定课表" }

                val tracked = database.scheduleChangeDao().read(scope.profileUuid, scope.semesterId)
                check(tracked != null && !tracked.deleted) { "学期修订记录缺失" }
                val courses = database.courseDao().getCoursesBySemesterOnce(scope.semesterId)
                    .map { it.toDomain() }.sortedBy(Course::id).readOnlyCopy()
                val policy = database.courseCalendarDao().get(scope.semesterId)?.decodePolicy() ?: CourseCalendarPolicy()
                StoredSchedule(semester.toDomain(), courses, policy.readOnlyCopy(), tracked.toRevision())
            }
        }
        // 日期计算可能跨多周，释放门禁后只使用已经复制的输入。
        val zone = stored.policy.resolveZone(deviceZoneId)
        val occurrences = resolveOccurrences(
            stored.semester, stored.courses, firstDate, lastDate, zone, fallback, stored.policy,
        ).readOnlyCopy()
        ScheduleSnapshot(
            scope, stored.revision, stored.semester, stored.courses, stored.policy, zone,
            fallback, firstDate, lastDate, occurrences,
        )
    }

    override suspend fun <T> claimAtRevision(
        scope: ScheduleScope,
        revision: ScopeRevision,
        fallbackSectionTimes: List<SectionTime>,
        claim: () -> T,
    ): Result<ScheduleRevisionClaim<T>> = runSuspendCatching {
        val expectedFallback = fallbackSectionTimes.toList()
        mutationGate.withProfileMutation {
            val isCurrent = database.withTransaction {
                val semester = database.semesterDao().getSemesterById(scope.semesterId)
                    ?: return@withTransaction false
                val owner = checkNotNull(database.timetableProfileDao().getProfileById(semester.profileId)) { "学期课表记录缺失" }
                if (owner.uuid != scope.profileUuid) return@withTransaction false
                val tracked = database.scheduleChangeDao().read(scope.profileUuid, scope.semesterId)
                check(tracked != null && !tracked.deleted) { "学期修订记录缺失" }
                tracked.toRevision() == revision
            }
            if (!isCurrent || settingsRepository.readCommittedSectionTimes() != expectedFallback) {
                return@withProfileMutation ScheduleRevisionClaim.Stale
            }
            currentCoroutineContext().ensureActive()
            ScheduleRevisionClaim.Current(claim())
        }
    }

    override suspend fun pendingChanges(limit: Int, consumer: String?): Result<List<PendingScheduleChange>> =
        runSuspendCatching {
            require(limit > 0) { "待读取的变更数量必须大于零" }
            requireValidConsumer(consumer)
            mutationGate.withProfileMutation {
                database.scheduleChangeDao().pending(limit, consumer).map { row ->
                    PendingScheduleChange(ScheduleScope(row.profileUuid, row.semesterId), row.toRevision(), row.deleted)
                }
            }
        }

    override suspend fun claimDeletion(
        change: PendingScheduleChange,
        claim: () -> Unit,
    ): Result<ScheduleRevisionClaim<Unit>> = runSuspendCatching {
        mutationGate.withProfileMutation {
            val (profileUuid, semesterId) = change.scope
            val current = database.scheduleChangeDao().read(profileUuid, semesterId)
            if (!change.deleted || current == null || !current.deleted || current.toRevision() != change.revision) {
                return@withProfileMutation ScheduleRevisionClaim.Stale
            }
            currentCoroutineContext().ensureActive()
            ScheduleRevisionClaim.Current(claim())
        }
    }

    override suspend fun acknowledge(change: PendingScheduleChange, consumer: String?): Result<Boolean> =
        runSuspendCatching {
            requireValidConsumer(consumer)
            val (profileUuid, semesterId) = change.scope
            val (generation, revision) = change.revision
            mutationGate.withProfileMutation {
                database.withTransaction {
                    val dao = database.scheduleChangeDao()
                    if (consumer == null) {
                        return@withTransaction dao.acknowledgeAggregate(profileUuid, semesterId, generation, revision) == 1
                    }
                    val current = dao.read(profileUuid, semesterId)
                    if (current == null || current.revision <= 0 || current.toRevision() != change.revision) {
                        return@withTransaction false
                    }
                    val receipt = ScheduleChangeReceiptEntity(consumer, profileUuid, semesterId, generation, revision)
                    if (dao.readReceipt(consumer, profileUuid, semesterId) == receipt) return@withTransaction false
                    dao.saveReceipt(receipt)
                    true
                }
            }
        }

    override suspend fun requestReconciliation(scope: ScheduleScope?): Result<Unit> = runSuspendCatching {
        mutationGate.withProfileMutation {
            // 删除留下的待处理记录由原有消费者清理，延迟通知无需再产生一条修订。
            database.scheduleChangeDao().requestReconciliation(scope?.profileUuid, scope?.semesterId)
            Unit
        }
    }

    private data class StoredSchedule(
        val semester: Semester,
        val courses: List<Course>,
        val policy: CourseCalendarPolicy,
        val revision: ScopeRevision,
    )

    private fun requireValidConsumer(consumer: String?) {
        require(consumer == null || (consumer.isNotBlank() && consumer.length <= 128)) { "无效的变更消费者名称" }
    }

    private fun ScheduleChangeEntity.toRevision() = ScopeRevision(generation, revision)

    private fun CourseCalendarPolicy.readOnlyCopy() = copy(
        defaultSectionTimes = defaultSectionTimes?.readOnlyCopy(),
        datedSectionTimes = datedSectionTimes.map { it.copy(sectionTimes = it.sectionTimes.readOnlyCopy()) }.readOnlyCopy(),
        teachingDayOverrides = teachingDayOverrides.readOnlyCopy(),
        occurrenceOverrides = occurrenceOverrides.readOnlyCopy(),
    )

    private fun <T> List<T>.readOnlyCopy(): List<T> = Collections.unmodifiableList(ArrayList(this))
}
