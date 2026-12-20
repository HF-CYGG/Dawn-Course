package com.dawncourse.core.data.repository

import androidx.room.withTransaction
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.entity.EduSyncRunEntity
import com.dawncourse.core.data.local.entity.EduSyncSourceEntity
import com.dawncourse.core.data.local.entity.SemesterEntity
import com.dawncourse.core.data.local.entity.toDomain
import com.dawncourse.core.data.local.entity.toDomainOrNull
import com.dawncourse.core.data.local.entity.toEntity
import com.dawncourse.core.domain.edusync.EduSyncBaseline
import com.dawncourse.core.domain.edusync.EduSyncInvalidation
import com.dawncourse.core.domain.edusync.EduSyncLease
import com.dawncourse.core.domain.edusync.EduSyncMode
import com.dawncourse.core.domain.edusync.EduSyncPlanner
import com.dawncourse.core.domain.edusync.EduSyncRemoteKey
import com.dawncourse.core.domain.edusync.EduSyncRemoteSnapshot
import com.dawncourse.core.domain.edusync.EduSyncRepository
import com.dawncourse.core.domain.edusync.EduSyncReview
import com.dawncourse.core.domain.edusync.EduSyncReviewDecision
import com.dawncourse.core.domain.edusync.EduSyncReviewExpiredException
import com.dawncourse.core.domain.edusync.EduSyncRun
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.edusync.EduSyncTarget
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.util.runSuspendCatching
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** 同步历史、上次可信远端、课表与 Outbox 在同一加密数据库内收口。 */
class EduSyncRepositoryImpl @Inject constructor(
    private val db: AppDatabase,
    private val gate: OperationalDataMutationGate,
    private val vault: CredentialsRepositoryImpl,
    private val startup: StartupSnapshotRuntime,
    private val activeSelection: ActiveProfileSelectionStore,
) : EduSyncRepository {
    private val dao get() = db.eduSyncDao()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeActiveTarget(scope: ScheduleScope, provider: SyncProviderType) =
        activeSelection.activeProfileId.flatMapLatest { profileId ->
            if (profileId == null) flowOf(null) else {
                db.syncSourceBindingDao().observeActiveBindingId(profileId, scope.profileUuid, scope.semesterId, provider.name)
                    .map { bindingId -> bindingId?.let { EduSyncTarget(scope, it) } }
            }
        }.distinctUntilChanged()

    override suspend fun pinRemoteTerm(target: EduSyncTarget, remoteTermKey: String): Result<Unit> = runSuspendCatching {
        require(remoteTermKey.isNotBlank() && remoteTermKey.length <= 160 && remoteTermKey.none(Char::isISOControl)) {
            "远端学期标识无效"
        }
        withCredentialTarget(target) { current, provider, generation ->
            if (provider != null && provider != current.provider) throw TargetInvalidated("教务凭据与来源绑定不一致")
            val old = dao.source(target.sourceBindingId)
            val pinned = EduSyncSourceEntity(target.sourceBindingId, target.scope.profileUuid,
                target.scope.semesterId, current.revision.generation, generation, remoteTermKey,
                calendarGson.toJson(StoredBaseline()))
            // 无持久凭据的显式前台授权没有跨会话身份，每次确认都从空基线开始。
            if (generation != null && old?.copy(baseline = pinned.baseline) == pinned) return@withCredentialTarget
            dao.redactRunsForBinding(target.sourceBindingId)
            dao.saveSource(pinned)
        }
    }

    override suspend fun enqueue(target: EduSyncTarget, mode: EduSyncMode): Result<EduSyncRun> = runSuspendCatching {
        withTarget(target) { current, source, generation ->
            val lease = EduSyncLease(target, current.provider, generation, current.revision.generation,
                current.revision, source.remoteTermKey)
            val pending = dao.pending(target.sourceBindingId, ACTIVE.map(EduSyncState::name))
            for (entity in pending) {
                val run = entity.decode()
                if (run.lease == lease && run.mode == mode) return@withTarget run
                if (run.lease == lease && run.state == EduSyncState.CONFLICT_PENDING) error("该来源已有待审阅变更")
                if (run.lease == lease && run.state in IN_FLIGHT + EduSyncState.COMMITTING) {
                    error("该来源已有同步在执行")
                }
                val invalidated = if (run.lease == lease) EduSyncState.CANCELED else EduSyncState.VALIDATION_FAILED
                val cause = when {
                    invalidated == EduSyncState.CANCELED -> null
                    run.state == EduSyncState.CONFLICT_PENDING -> EduSyncInvalidation.REVIEW_EXPIRED
                    else -> EduSyncInvalidation.TARGET_CHANGED
                }
                update(run, invalidated, review = null, invalidation = cause)
            }
            val now = System.currentTimeMillis()
            val initial = if (mode == EduSyncMode.BACKGROUND && generation == null) EduSyncState.NEEDS_AUTHENTICATION else EduSyncState.QUEUED
            val run = EduSyncRun(UUID.randomUUID().toString(), lease, mode, initial, now, now)
            dao.insertRun(run.encode(review = null))
            run
        }
    }

    override suspend fun readRun(runId: String): EduSyncRun? = dao.run(runId)?.decode()

    override suspend fun verifyFetchLease(runId: String): Result<EduSyncRun> = runSuspendCatching {
        val started = requireRun(runId).decode()
        withTarget(started.lease.target) { current, source, generation ->
            val run = requireRun(runId).decode()
            require(run.state in ACTIVE && run.state != EduSyncState.COMMITTING) { "教务任务已关闭" }
            requireCurrent(run.lease, current, source, generation)
            run
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeHistory(target: EduSyncTarget) =
        dao.observeHistory(target.sourceBindingId, target.scope.profileUuid, target.scope.semesterId)
            .map { rows ->
                rows.map { row ->
                    val run = row.run.decode()
                    if (!row.reviewIsCurrent && run.invalidation == null) {
                        run.copy(invalidation = EduSyncInvalidation.REVIEW_EXPIRED)
                    } else run
                }
            }
            .flatMapLatest { runs ->
                if (runs.none { it.state == EduSyncState.CONFLICT_PENDING && it.invalidation == null }) {
                    flowOf(runs)
                } else {
                    vault.observeCredentialGeneration(target.scope.profileUuid).map { identity ->
                        runs.map { run ->
                            val credentialMatches = identity != null && identity.second == run.lease.credentialGeneration &&
                                (identity.first == null || identity.first == run.lease.provider)
                            if (!credentialMatches && run.state == EduSyncState.CONFLICT_PENDING && run.invalidation == null) {
                                run.copy(invalidation = EduSyncInvalidation.REVIEW_EXPIRED)
                            } else run
                        }
                    }
                }
            }.distinctUntilChanged()

    override suspend fun reportStage(runId: String, stage: EduSyncState): Result<EduSyncRun> = runSuspendCatching {
        gate.withProfileMutation {
            db.withTransaction {
                val entry = requireRun(runId)
                val run = entry.decode()
                if (run.state == stage && stage in REPORTABLE) return@withTransaction run
                require(allowedStage(run.state, stage)) { "无效的教务同步状态转换" }
                update(run, stage, review = null)
            }
        }
    }

    override suspend fun acceptSnapshot(runId: String, snapshot: EduSyncRemoteSnapshot): Result<EduSyncRun> =
        runSuspendCatching { claimValidation(runId) }.fold(onSuccess = { run ->
            validateAndStage(run, snapshot).onFailure { recordValidationFailure(runId) }
        }, onFailure = { Result.failure(it) })

    private suspend fun claimValidation(runId: String): EduSyncRun = gate.withProfileMutation {
        db.withTransaction {
            val entry = requireRun(runId)
            val run = entry.decode()
            require(run.state == EduSyncState.FETCHING || run.state == EduSyncState.PARSING) { "同步结果已被处理或已取消" }
            update(run, EduSyncState.VALIDATING, review = null)
        }
    }

    private suspend fun validateAndStage(run: EduSyncRun, snapshot: EduSyncRemoteSnapshot): Result<EduSyncRun> =
        runSuspendCatching {
            val runId = run.id
            val weekCount = requireNotNull(db.semesterDao().getSemesterById(run.lease.target.scope.semesterId)).weekCount
            val validated = EduSyncPlanner.validate(run.lease, snapshot, weekCount)
            reportStage(runId, EduSyncState.DIFFING).getOrThrow()
            val staged = withTarget(run.lease.target) { current, source, generation ->
                requireCurrent(run.lease, current, source, generation)
                val entry = requireRun(runId)
                require(entry.decode().state == EduSyncState.DIFFING) { "教务任务已停止或已更换状态" }
                val plan = plan(runId, current.semester.id, source, validated)
                val review = StoredReview(validated, emptyMap())
                val needsReview = plan.risks.isNotEmpty() || plan.changes.any { it.requiresDecision }
                update(run.copy(reviewCount = plan.changes.size),
                    if (needsReview) EduSyncState.CONFLICT_PENDING else EduSyncState.COMMITTING, review)
            }
            if (staged.state == EduSyncState.COMMITTING) resumeCommit(runId).getOrThrow() else staged
        }

    override suspend fun readReview(runId: String): Result<EduSyncReview> = runSuspendCatching {
        withPendingReview(runId) { run, current, source, review -> plan(run.id, current.semester.id, source, review.snapshot) }
    }

    override suspend fun applyReview(runId: String, decisions: Map<String, EduSyncReviewDecision>): Result<EduSyncRun> =
        runSuspendCatching {
            withPendingReview(runId) { run, current, source, review ->
                val plan = plan(runId, current.semester.id, source, review.snapshot)
                val required = plan.changes.filter { it.requiresDecision }.associateBy { it.id }
                require(decisions.keys == required.keys && decisions.all { (id, decision) ->
                    decision == EduSyncReviewDecision.KEEP_LOCAL || required.getValue(id).canAdoptRemote
                }) { "请完成所有审阅，受保护的本地课程只能保留" }
                update(run, EduSyncState.COMMITTING, review.copy(decisions = decisions.toMap()))
            }
            try {
                resumeCommit(runId).getOrThrow()
            } catch (_: TargetInvalidated) {
                throw EduSyncReviewExpiredException()
            }
        }

    private suspend fun <T> withPendingReview(
        runId: String,
        block: suspend (EduSyncRun, CurrentTarget, EduSyncSourceEntity, StoredReview) -> T,
    ): T {
        val original = requireRun(runId).decode().requirePendingReview()
        return try {
            withTarget(original.lease.target) { current, source, generation ->
                val entry = requireRun(runId)
                val run = entry.decode().requirePendingReview()
                requireCurrent(run.lease, current, source, generation)
                block(run, current, source, entry.review())
            }
        } catch (_: TargetInvalidated) {
            // 失败结果在事务外返回，过期历史和隐私清理保持已提交。
            gate.withProfileMutation {
                db.withTransaction {
                    val run = dao.run(runId)?.decode() ?: return@withTransaction
                    if (run.state == EduSyncState.CONFLICT_PENDING) {
                        update(run, EduSyncState.VALIDATION_FAILED, null, EduSyncInvalidation.REVIEW_EXPIRED)
                    }
                }
            }
            throw EduSyncReviewExpiredException()
        }
    }

    private fun EduSyncRun.requirePendingReview(): EduSyncRun {
        if (invalidation != null) throw EduSyncReviewExpiredException()
        require(state == EduSyncState.CONFLICT_PENDING) { "该任务没有待审阅变更" }
        return this
    }

    override suspend fun resumeCommit(runId: String): Result<EduSyncRun> = runSuspendCatching {
        val run = requireRun(runId).decode()
        if (run.state in setOf(EduSyncState.NOTIFYING, EduSyncState.SUCCESS, EduSyncState.NO_CHANGES)) return@runSuspendCatching run
        withTarget(run.lease.target, invalidateStartup = true) { current, source, generation ->
            val entry = requireRun(runId)
            val latest = entry.decode()
            if (latest.state in setOf(EduSyncState.NOTIFYING, EduSyncState.SUCCESS, EduSyncState.NO_CHANGES)) return@withTarget latest
            require(latest.state == EduSyncState.COMMITTING) { "该同步未获提交许可" }
            requireCurrent(latest.lease, current, source, generation)
            val review = entry.review()
            val plan = plan(runId, current.semester.id, source, review.snapshot)
            val count = commitPlan(current.semester.id, source, review, plan)
            val revision = readTarget(latest.lease.target).revision
            update(latest.copy(appliedCount = count, committedRevision = revision),
                if (count == 0) EduSyncState.NO_CHANGES else EduSyncState.NOTIFYING,
                review = null)
        }
    }.onFailure { recordValidationFailure(runId, if (it is TargetInvalidated) EduSyncInvalidation.REVIEW_EXPIRED else null) }

    override suspend fun pendingNotificationRunIds(limit: Int): Result<List<String>> = runSuspendCatching {
        require(limit > 0) { "待读取的通知数量必须大于零" }
        val ready = mutableListOf<String>()
        var afterId: String? = null
        while (ready.size < limit) {
            val page = gate.withProfileMutation { dao.notificationRunIds(afterId, limit - ready.size) }
            if (page.isEmpty()) break
            for (runId in page) {
                if (resolveNotificationRun(runId, acknowledge = false) != null) ready.add(runId)
            }
            afterId = page.last()
        }
        ready
    }

    override suspend fun verifyEffectLease(runId: String): Result<EduSyncRun> = runSuspendCatching {
        checkNotNull(resolveNotificationRun(runId, acknowledge = false)) { "该同步没有有效的待对账效果" }
    }

    override suspend fun acknowledgeEffects(runId: String): Result<EduSyncRun> = runSuspendCatching {
        checkNotNull(resolveNotificationRun(runId, acknowledge = true)) { "该同步没有有效的待确认效果" }
    }

    /** 领取候选、投递前验证和确认共用同一已提交证明。 */
    private suspend fun resolveNotificationRun(runId: String, acknowledge: Boolean): EduSyncRun? = gate.withProfileMutation {
        val run = dao.run(runId)?.decode() ?: return@withProfileMutation null
        if (run.state != EduSyncState.NOTIFYING) {
            return@withProfileMutation run.takeIf { acknowledge && it.state == EduSyncState.SUCCESS }
        }
        val target = run.lease.target
        withCredentialTransactionHeld(target) { provider, generation ->
            try {
                val current = readTarget(target)
                val source = requireTargetSource(target, current, provider, generation)
                requireCurrent(run.lease, current, source, generation, checkRevision = false)
                val committed = run.committedRevision
                if (committed == null || committed.generation != current.revision.generation ||
                    committed.revision !in run.lease.revision.revision..current.revision.revision
                ) throw TargetInvalidated("教务通知对应的课表修订已失效")
            } catch (invalid: TargetInvalidated) {
                val reason = if (run.lease.credentialGeneration != generation) EduSyncInvalidation.AUTHORIZATION_CHANGED
                    else invalid.invalidation
                val history = run.copy(lease = run.lease.copy(credentialGeneration = null, remoteTermKey = ""))
                update(history, EduSyncState.CANCELED, review = null, invalidation = reason)
                return@withCredentialTransactionHeld null
            }
            if (acknowledge) update(run, EduSyncState.SUCCESS, review = null) else run
        }
    }

    /** 网络结果落库前只在这里取得凭据锁，并在 Room 事务内重新复核实际状态。 */
    private suspend fun <T> withTarget(
        target: EduSyncTarget,
        invalidateStartup: Boolean = false,
        block: suspend (CurrentTarget, EduSyncSourceEntity, String?) -> T,
    ): T = withCredentialTarget(target, invalidateStartup) { current, provider, generation ->
        val source = try {
            requireTargetSource(target, current, provider, generation)
        } catch (invalid: TargetInvalidated) {
            // 凭据已换代时保留清理提交，再返回失效。
            return@withCredentialTarget Result.failure<T>(invalid)
        }
        Result.success(block(current, source, generation))
    }.getOrThrow()

    private suspend fun requireTargetSource(
        target: EduSyncTarget,
        current: CurrentTarget,
        provider: SyncProviderType?,
        generation: String?,
    ): EduSyncSourceEntity {
        val source = dao.source(target.sourceBindingId)
        if (source == null || source.restoreEpoch != current.revision.generation ||
            source.profileUuid != target.scope.profileUuid || source.semesterId != target.scope.semesterId
        ) throw TargetInvalidated("请重新确认当前教务来源和远端学期")
        if (source.credentialGeneration != generation || (provider != null && provider != current.provider)) {
            // 进程可能在凭据文件换代后退出。检测到旧行时先提交清理，再返回任务失效。
            dao.deleteSource(target.sourceBindingId)
            dao.redactRunsForBinding(target.sourceBindingId)
            throw TargetInvalidated("请重新确认当前教务来源和远端学期", EduSyncInvalidation.AUTHORIZATION_CHANGED)
        }
        return source
    }

    private suspend fun <T> withCredentialTarget(
        target: EduSyncTarget,
        invalidateStartup: Boolean = false,
        block: suspend (CurrentTarget, SyncProviderType?, String?) -> T,
    ): T = gate.withProfileMutation {
        val write = suspend {
            withCredentialTransactionHeld(target) { provider, generation ->
                block(readTarget(target), provider, generation)
            }
        }
        if (invalidateStartup) startup.withScheduleMutation(write) else write()
    }

    /** 调用方已经持有业务门禁与课表锁。 */
    private suspend fun <T> withCredentialTransactionHeld(
        target: EduSyncTarget,
        block: suspend (SyncProviderType?, String?) -> T,
    ): T = vault.withCredentialGeneration(target.scope.profileUuid) { provider, generation ->
        db.withTransaction { block(provider, generation) }
    }

    private suspend fun readTarget(target: EduSyncTarget): CurrentTarget {
        val semester = db.semesterDao().getSemesterById(target.scope.semesterId) ?: throw TargetInvalidated("同步学期不存在")
        val profile = db.timetableProfileDao().getProfileById(semester.profileId) ?: throw TargetInvalidated("同步课表不存在")
        val binding = db.syncSourceBindingDao().getBySemesterOnce(semester.id)?.toDomainOrNull()
        if (profile.uuid != target.scope.profileUuid || binding == null || binding.profileId != profile.id ||
            binding.sourceBindingId != target.sourceBindingId
        ) throw TargetInvalidated("教务来源绑定已变化")
        val stamp = db.scheduleChangeDao().read(profile.uuid, semester.id)
        check(stamp != null && !stamp.deleted) { "现有同步学期缺少有效修订记录" }
        return CurrentTarget(semester, binding.provider, ScopeRevision(stamp.generation, stamp.revision))
    }

    private fun requireCurrent(lease: EduSyncLease, current: CurrentTarget, source: EduSyncSourceEntity,
        generation: String?, checkRevision: Boolean = true) {
        if (lease.provider != current.provider || lease.credentialGeneration != generation ||
            lease.restoreEpoch != source.restoreEpoch || lease.remoteTermKey != source.remoteTermKey ||
            (checkRevision && lease.revision != current.revision)
        ) throw TargetInvalidated("课表版本、教务授权或恢复代际已变化，请重新同步")
    }

    private suspend fun plan(runId: String, semesterId: Long, source: EduSyncSourceEntity, snapshot: EduSyncRemoteSnapshot): EduSyncReview {
        val courses = db.courseDao().getCoursesBySemesterOnce(semesterId).map { it.toDomain() }
        val scheduled = db.courseCalendarDao().get(semesterId)?.decodePolicy()?.occurrenceOverrides.orEmpty()
            .mapTo(hashSetOf()) { it.courseId }
        scheduled += courses.filter { it.originId > 0 && it.originId != it.id }.map { it.originId }
        val baseline = source.base()
        return EduSyncPlanner.plan(runId, baseline.courses, courses, snapshot, scheduled, baseline.weakAdoptions)
    }

    private suspend fun commitPlan(semesterId: Long, source: EduSyncSourceEntity, review: StoredReview,
        plan: EduSyncReview): Int {
        val baseline = source.base()
        val localIds = baseline.courses.associate { it.key to it.localId }.toMutableMap()
        val weakAdoptions = baseline.weakAdoptions.toMutableMap()
        val newBaselines = mutableMapOf<EduSyncRemoteKey, Course>()
        var count = 0
        for (change in plan.changes) {
            // 无冲突字段始终合入。显式保留本地只解决该条记录的冲突字段。
            val adopt = !change.requiresDecision || review.decisions[change.id] == EduSyncReviewDecision.ADOPT_REMOTE
            val update = change.update
            if (adopt) check(change.canAdoptRemote) { "教务变更引用了受保护课程" }
            when {
                update != null -> {
                    val candidate = if (adopt) update.adoptRemote else update.keepLocal
                    val before = requireNotNull(change.before)
                    check(candidate.id == before.id && candidate.semesterId == semesterId) { "教务变更与本地归属不一致" }
                    if (candidate != before) {
                        db.courseDao().updateCourse(candidate.toEntity())
                        count++
                    }
                    if (adopt && update.protectedFields.isNotEmpty()) {
                        val key = requireNotNull(change.key)
                        val prior = baseline.courses.first { it.key == key }
                        newBaselines[key] = EduSyncPlanner.retainProtectedBaseline(prior.remote, requireNotNull(change.after),
                            update.protectedFields)
                    }
                }
                adopt && change.after == null -> {
                    db.courseDao().deleteCourseById(requireNotNull(change.before).id)
                    count++
                }
                adopt -> {
                    val after = requireNotNull(change.after)
                    val inserted = db.courseDao().insertCourse(after.copy(semesterId = semesterId).toEntity())
                    val key = change.key
                    if (key == null) weakAdoptions[EduSyncPlanner.weakFingerprint(after)] = inserted
                    else localIds[key] = inserted
                    count++
                }
            }
        }
        val currentIds = db.courseDao().getCoursesBySemesterOnce(semesterId).mapTo(hashSetOf()) { it.id }
        val explicitlyMissing = plan.changes.filter { it.after == null }.mapNotNull { it.key }.toSet()
        val returned = review.snapshot.rows.mapNotNull { it.key }.toSet()
        // 被弱标识精确覆盖的存量只保留原来源关系，等待可信标识重新出现。
        val preserved = baseline.courses.filter { it.key !in returned && it.key !in explicitlyMissing && it.localId in currentIds }
        val next = review.snapshot.rows.mapNotNull { row ->
            row.key?.let { key -> EduSyncBaseline(key, localIds[key]?.takeIf(currentIds::contains), newBaselines[key] ?: row.course) }
        }
        dao.saveSource(source.copy(baseline = calendarGson.toJson(StoredBaseline(next + preserved,
            weakAdoptions.filterValues(currentIds::contains)))))
        return count
    }

    private suspend fun recordValidationFailure(runId: String, invalidation: EduSyncInvalidation? = null) {
        runSuspendCatching {
            gate.withProfileMutation {
                db.withTransaction {
                    val entry = dao.run(runId) ?: return@withTransaction
                    val current = entry.decode()
                    if (current.state in setOf(EduSyncState.VALIDATING, EduSyncState.DIFFING, EduSyncState.COMMITTING)) {
                        update(current, EduSyncState.VALIDATION_FAILED, review = null, invalidation = invalidation)
                    }
                }
            }
        }
    }

    private fun allowedStage(from: EduSyncState, to: EduSyncState): Boolean = when (to) {
        EduSyncState.FETCHING -> from in IN_FLIGHT + setOf(EduSyncState.QUEUED, EduSyncState.RETRY_SCHEDULED,
            EduSyncState.NEEDS_AUTHENTICATION, EduSyncState.NEEDS_CAMPUS_NETWORK)
        EduSyncState.PARSING -> from == EduSyncState.FETCHING
        EduSyncState.DIFFING -> from == EduSyncState.VALIDATING
        EduSyncState.RETRY_SCHEDULED -> from == EduSyncState.NETWORK_FAILED
        EduSyncState.CANCELED -> from in ACTIVE - EduSyncState.COMMITTING
        in SOURCE_FAILURES -> from in IN_FLIGHT + EduSyncState.QUEUED
        else -> false
    }

    private suspend fun requireRun(runId: String) = dao.run(runId) ?: error("同步任务不存在")

    private suspend fun update(
        run: EduSyncRun,
        state: EduSyncState,
        review: StoredReview?,
        invalidation: EduSyncInvalidation? = run.invalidation,
    ): EduSyncRun {
        val next = run.copy(state = state, updatedAt = System.currentTimeMillis(), invalidation = invalidation)
        dao.updateRun(next.encode(review))
        return next
    }

    private fun EduSyncRun.encode(review: StoredReview?) = EduSyncRunEntity(
        id = id, sourceBindingId = lease.target.sourceBindingId, profileUuid = lease.target.scope.profileUuid,
        semesterId = lease.target.scope.semesterId, state = state.name, createdAt = createdAt, updatedAt = updatedAt,
        mode = mode.name, provider = lease.provider.name, credentialGeneration = lease.credentialGeneration,
        restoreEpoch = lease.restoreEpoch, revision = lease.revision.revision, remoteTermKey = lease.remoteTermKey.takeIf { it.isNotEmpty() },
        appliedCount = appliedCount, reviewCount = reviewCount, committedRevision = committedRevision?.revision,
        invalidation = invalidation?.name, reviewJson = review?.let(calendarGson::toJson),
    )

    private fun EduSyncRunEntity.decode() = EduSyncRun(
        id = id, lease = EduSyncLease(EduSyncTarget(ScheduleScope(profileUuid, semesterId), sourceBindingId),
            SyncProviderType.valueOf(provider), credentialGeneration, restoreEpoch, ScopeRevision(restoreEpoch, revision), remoteTermKey.orEmpty()),
        mode = EduSyncMode.valueOf(mode), state = EduSyncState.valueOf(state), createdAt = createdAt, updatedAt = updatedAt,
        appliedCount = appliedCount, reviewCount = reviewCount, committedRevision = committedRevision?.let { ScopeRevision(restoreEpoch, it) },
        invalidation = invalidation?.let(EduSyncInvalidation::valueOf),
    )
    private fun EduSyncRunEntity.review() = calendarGson.fromJson(requireNotNull(reviewJson), StoredReview::class.java)
    private fun EduSyncSourceEntity.base() = calendarGson.fromJson(baseline, StoredBaseline::class.java)

    private data class StoredReview(val snapshot: EduSyncRemoteSnapshot, val decisions: Map<String, EduSyncReviewDecision>)
    private data class StoredBaseline(
        val courses: List<EduSyncBaseline> = emptyList(),
        val weakAdoptions: Map<String, Long> = emptyMap(),
    )
    private data class CurrentTarget(val semester: SemesterEntity, val provider: SyncProviderType, val revision: ScopeRevision)
    private class TargetInvalidated(
        message: String,
        val invalidation: EduSyncInvalidation = EduSyncInvalidation.TARGET_CHANGED,
    ) : IllegalStateException(message)

    private companion object {
        val IN_FLIGHT = setOf(EduSyncState.FETCHING, EduSyncState.PARSING, EduSyncState.VALIDATING, EduSyncState.DIFFING)
        val ACTIVE = IN_FLIGHT + setOf(EduSyncState.QUEUED, EduSyncState.RETRY_SCHEDULED, EduSyncState.COMMITTING,
            EduSyncState.CONFLICT_PENDING, EduSyncState.NEEDS_AUTHENTICATION, EduSyncState.NEEDS_CAMPUS_NETWORK)
        val SOURCE_FAILURES = setOf(EduSyncState.NEEDS_AUTHENTICATION, EduSyncState.NEEDS_CAMPUS_NETWORK,
            EduSyncState.PARSE_FAILED, EduSyncState.VALIDATION_FAILED, EduSyncState.NETWORK_FAILED)
        val REPORTABLE = IN_FLIGHT + SOURCE_FAILURES + setOf(EduSyncState.RETRY_SCHEDULED, EduSyncState.CANCELED)
    }
}
