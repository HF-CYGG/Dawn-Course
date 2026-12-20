package com.dawncourse.feature.settings

import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.ProfileCreationRequest
import com.dawncourse.core.domain.model.ProfileDeletionImpact
import com.dawncourse.core.domain.model.ProfileMutationResult
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.SemesterDeletionImpact
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.model.TimetableProfileSummary
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 使用假仓库验证多课表 ViewModel 的用户操作与一次性事件。 */
class ProfileManagementViewModelTest {
    private val profile = TimetableProfile(
        id = 1L,
        uuid = "00000000-0000-0000-0000-000000000001",
        name = "主课表",
        activeSemesterId = 10L,
    )
    private val semester = Semester(
        id = 10L,
        profileId = profile.id,
        name = "2026 秋",
        startDate = 1L,
        weekCount = 18,
    )
    private val activeContext = ActiveTimetableContext(profile = profile, semester = semester)

    @Test
    fun summaryBuildsRowsWithRealCourseCountAndEmptyState() {
        val emptyProfile = profile.copy(
            id = 2L,
            uuid = "00000000-0000-0000-0000-000000000002",
            name = "空课表",
            activeSemesterId = null,
        )
        val repository = FakeProfileRepository(
            initialSummaries = listOf(
                TimetableProfileSummary(profile, semester, 1, 7, true),
                TimetableProfileSummary(emptyProfile, null, 0, 0, false),
            ),
            initialContext = activeContext,
            semesters = mapOf(profile.id to listOf(semester), emptyProfile.id to emptyList()),
        )
        val viewModel = createViewModel(repository)

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals(7, state.profiles.first().courseCount)
        assertEquals("2026 秋", state.profiles.first().activeSemesterName)
        assertTrue(state.profiles.last().isEmptyProfile)
    }

    @Test
    fun threeCreationModesReachRepositoryUnchanged() {
        val repository = FakeProfileRepository(summary(), activeContext, mapOf(profile.id to listOf(semester)))
        val viewModel = createViewModel(repository)
        val drafts = listOf(
            ProfileCreationDraft(ProfileCreationMode.EMPTY, "空课表"),
            ProfileCreationDraft(
                mode = ProfileCreationMode.WITH_SEMESTER,
                profileName = "新学期",
                semesterName = "2027 春",
                startDate = "2027-02-22",
                weekCount = "16",
            ),
            ProfileCreationDraft(ProfileCreationMode.CLONE_CURRENT, "副本"),
        )

        drafts.forEach { draft ->
            viewModel.openCreateDialog()
            viewModel.updateCreateDraft(draft)
            viewModel.createProfile()
        }

        assertEquals(3, repository.created.size)
        assertTrue(repository.created[0] is ProfileCreationRequest.Empty)
        assertTrue(repository.created[1] is ProfileCreationRequest.WithSemester)
        assertEquals(profile.id, (repository.created[2] as ProfileCreationRequest.Clone).sourceProfileId)
    }

    @Test
    fun switchRenameSemesterAndCreateSemesterUseProfileRepository() {
        val repository = FakeProfileRepository(summary(), activeContext, mapOf(profile.id to listOf(semester)))
        val viewModel = createViewModel(repository)

        viewModel.switchProfile(profile.id)
        viewModel.renameProfile(profile.id, "新名称")
        viewModel.setActiveSemester(profile.id, semester.id)
        viewModel.createSemester(profile.id, "2027 春", "2027-02-22", "16")

        assertEquals(listOf(profile.id), repository.switched)
        assertEquals(listOf(profile.id to "新名称"), repository.renamed)
        assertEquals(listOf(profile.id to semester.id), repository.activeSemesters)
        assertEquals("2027 春", repository.createdSemesters.single().second.name)
    }

    @Test
    fun semesterPickerCannotBeDismissedOrReplacedWhileSelectionIsSaving() = runBlocking {
        val pending = CompletableDeferred<ProfileMutationResult>()
        val repository = FakeProfileRepository(
            initialSummaries = summary(),
            initialContext = activeContext,
            semesters = mapOf(profile.id to listOf(semester)),
            pendingSemesterSelection = pending,
        )
        val viewModel = createViewModel(repository)
        viewModel.openSemesterPicker(profile.id)
        viewModel.setActiveSemester(profile.id, semester.id)
        withTimeout(1_000L) { viewModel.uiState.first { it.isMutating } }

        viewModel.dismissDialog()
        viewModel.openCreateSemesterDialog(profile.id)
        assertEquals(ProfileManagementDialog.SemesterPicker(profile.id), viewModel.uiState.value.dialog)

        pending.complete(ProfileMutationResult.Rejected("模拟学期保存失败"))
        withTimeout(1_000L) { viewModel.uiState.first { !it.isMutating } }
        viewModel.dismissDialog()
        assertEquals(ProfileManagementDialog.None, viewModel.uiState.value.dialog)
    }

    @Test
    fun semesterDeletionCancelAndRetryStayInSamePickerAndSubmitOnlyCurrentConfirmation() = runBlocking {
        val pendingPreview = CompletableDeferred<SemesterDeletionImpact?>()
        val previewDuringExit = CompletableDeferred<SemesterDeletionImpact?>()
        val pendingDelete = CompletableDeferred<ProfileMutationResult>()
        val impact = SemesterDeletionImpact(
            profileId = profile.id,
            profileName = profile.name,
            scope = ScheduleScope(profile.uuid, semester.id),
            revision = ScopeRevision("generation", 1L),
            semesterName = semester.name,
            semesterStartDate = semester.startDate,
            courseCount = 7,
            isActive = true,
            fallbackSemester = null,
        )
        val repository = FakeProfileRepository(
            summary(), activeContext, mapOf(profile.id to listOf(semester)),
            semesterDeletionImpact = impact,
            pendingSemesterPreviews = listOf(pendingPreview, previewDuringExit).iterator(),
            semesterDeletionResults = listOf(
                pendingDelete,
                CompletableDeferred<ProfileMutationResult>(
                    ProfileMutationResult.Success(ActiveTimetableContext(profile.copy(activeSemesterId = null))),
                ),
            ).iterator(),
        )
        val viewModel = createViewModel(repository)

        suspend fun confirmation(): SemesterDeletion.Confirmation = withTimeout(1_000L) {
            val state = viewModel.uiState.first {
                (it.dialog as? ProfileManagementDialog.SemesterPicker)?.deletion is SemesterDeletion.Confirmation
            }
            val picker = state.dialog as ProfileManagementDialog.SemesterPicker
            picker.deletion as SemesterDeletion.Confirmation
        }

        viewModel.openSemesterPicker(profile.id)
        viewModel.requestSemesterDeletion(profile.id + 1, semester.id)
        assertTrue(repository.previewedSemesters.isEmpty())
        viewModel.requestSemesterDeletion(profile.id, semester.id)
        withTimeout(1_000L) {
            viewModel.uiState.first { it.dialog == ProfileManagementDialog.SemesterPicker(profile.id, SemesterDeletion.Loading(semester.id)) }
        }
        viewModel.dismissDialog()
        pendingPreview.complete(impact)
        assertEquals(ProfileManagementDialog.SemesterPicker(profile.id), viewModel.uiState.value.dialog)

        viewModel.requestSemesterDeletion(profile.id, semester.id)
        withTimeout(1_000L) {
            viewModel.uiState.first {
                (it.dialog as? ProfileManagementDialog.SemesterPicker)?.deletion is SemesterDeletion.Loading
            }
        }
        // 模拟返回退场期间读到预览，窗口完成退场后才调用关闭回调。
        previewDuringExit.complete(impact)
        val canceled = confirmation()
        assertEquals(impact, canceled.impact)
        viewModel.dismissDialog()
        viewModel.confirmSemesterDeletion(canceled)
        assertEquals(ProfileManagementDialog.SemesterPicker(profile.id), viewModel.uiState.value.dialog)
        assertTrue(repository.deletedSemesters.isEmpty())

        viewModel.requestSemesterDeletion(profile.id, semester.id)
        val submitted = confirmation()
        viewModel.confirmSemesterDeletion(canceled)
        assertTrue(repository.deletedSemesters.isEmpty())
        viewModel.confirmSemesterDeletion(submitted)
        viewModel.confirmSemesterDeletion(submitted)
        viewModel.dismissDialog()
        assertEquals(listOf(impact), repository.deletedSemesters)
        assertTrue(viewModel.uiState.value.isMutating)
        pendingDelete.complete(ProfileMutationResult.Rejected("预览已过期"))
        withTimeout(1_000L) {
            viewModel.uiState.first { it.dialog == ProfileManagementDialog.SemesterPicker(profile.id, deletionFailed = true) }
        }
        viewModel.confirmSemesterDeletion(submitted)
        assertEquals(listOf(impact), repository.deletedSemesters)

        viewModel.requestSemesterDeletion(profile.id, semester.id)
        viewModel.confirmSemesterDeletion(confirmation())
        withTimeout(1_000L) {
            viewModel.uiState.first {
                it.dialog == ProfileManagementDialog.SemesterPicker(profile.id) &&
                    it.semestersByProfile[profile.id]?.isEmpty() == true
            }
        }
        assertEquals(List(4) { profile.id to semester.id }, repository.previewedSemesters)
        assertEquals(listOf(impact, impact), repository.deletedSemesters)
    }

    @Test
    fun deletionRequiresPreviewAndShowsAllImpactCounts() = runBlocking {
        val second = profile.copy(
            id = 2L,
            uuid = "00000000-0000-0000-0000-000000000002",
            name = "备用",
            activeSemesterId = null,
        )
        val previewUuid = "00000000-0000-0000-0000-000000000003"
        val impact = ProfileDeletionImpact(
            profileId = profile.id,
            profileUuid = previewUuid,
            profileName = profile.name,
            semesterCount = 2,
            courseCount = 12,
            sourceBindingCount = 3,
            credentialCount = 1,
            isActive = true,
            remainingProfileCount = 2,
            semesterRevisions = mapOf(
                ScheduleScope(previewUuid, semester.id) to ScopeRevision("first-term", 3L),
                ScheduleScope(previewUuid, semester.id + 1) to ScopeRevision("second-term", 6L),
            ),
        )
        val repository = FakeProfileRepository(
            initialSummaries = summary() + TimetableProfileSummary(second, null, 0, 0, false),
            initialContext = activeContext,
            semesters = mapOf(profile.id to listOf(semester), second.id to emptyList()),
            deletionImpact = impact,
        )
        val viewModel = createViewModel(repository)

        viewModel.requestDeletion(profile.id)
        val dialog = viewModel.uiState
            .first { it.dialog is ProfileManagementDialog.DeleteConfirmation }
            .dialog as ProfileManagementDialog.DeleteConfirmation
        assertEquals(impact.profileName, dialog.impact.profileName)
        assertEquals(impact.profileUuid, dialog.impact.profileUuid)
        assertEquals(impact.sourceBindingCount, dialog.impact.sourceBindingCount)
        assertEquals(impact.credentialCount, dialog.impact.credentialCount)
        assertEquals(impact.semesterRevisions, dialog.impact.semesterRevisions)
        assertTrue(viewModel.uiState.first { it.canConfirmDeletion }.canConfirmDeletion)

        viewModel.confirmDeletion(dialog.impact)
        assertEquals(listOf(impact), repository.deleted)
    }

    @Test
    fun canceledDeletionPreviewCannotReplaceCurrentDialogOrPublishStaleFailure() = runBlocking {
        val second = profile.copy(id = 2L, name = "备用", activeSemesterId = null)
        val impact = ProfileDeletionImpact(
            profileId = profile.id,
            profileUuid = profile.uuid,
            profileName = profile.name,
            semesterCount = 2,
            courseCount = 12,
            sourceBindingCount = 3,
            credentialCount = 1,
            isActive = true,
            remainingProfileCount = 2,
            semesterRevisions = mapOf(
                ScheduleScope(profile.uuid, semester.id) to ScopeRevision("first-term", 3L),
                ScheduleScope(profile.uuid, semester.id + 1) to ScopeRevision("second-term", 6L),
            ),
        )
        val previews = List(4) { CompletableDeferred<ProfileDeletionImpact?>() }
        val repository = FakeProfileRepository(
            initialSummaries = summary() + TimetableProfileSummary(second, null, 0, 0, false),
            initialContext = activeContext,
            semesters = mapOf(profile.id to listOf(semester), second.id to emptyList()),
            pendingPreviews = previews.iterator(),
        )
        val viewModel = createViewModel(repository)

        viewModel.requestDeletion(profile.id)
        viewModel.dismissDialog()
        previews[0].complete(impact)
        assertEquals(ProfileManagementDialog.None, viewModel.uiState.value.dialog)

        viewModel.requestDeletion(profile.id)
        viewModel.dismissDialog()
        viewModel.openRenameDialog(profile.id, profile.name)
        previews[1].completeExceptionally(IllegalStateException("preview failed"))
        assertTrue(viewModel.uiState.value.dialog is ProfileManagementDialog.Rename)

        viewModel.requestDeletion(profile.id)
        viewModel.dismissDialog()
        viewModel.requestDeletion(profile.id)
        previews[2].complete(impact)
        assertTrue(viewModel.uiState.value.dialog is ProfileManagementDialog.DeletePreviewLoading)

        val refreshed = impact.copy(
            courseCount = 13,
            semesterRevisions = impact.semesterRevisions.mapValues { (_, version) -> version.copy(revision = version.revision + 1) },
        )
        previews[3].complete(refreshed)
        val confirmation = viewModel.uiState.value.dialog as ProfileManagementDialog.DeleteConfirmation
        assertEquals(13, confirmation.impact.courseCount)
        viewModel.confirmDeletion()
        assertEquals(listOf(refreshed), repository.deleted)
        assertTrue(withTimeout(1_000L) { viewModel.events.first() } is ProfileManagementEvent.MutationSucceeded)
    }

    @Test
    fun lastProfileCannotRequestDeletion() = runBlocking {
        val repository = FakeProfileRepository(summary(), activeContext, mapOf(profile.id to listOf(semester)))
        val viewModel = createViewModel(repository)

        viewModel.requestDeletion(profile.id)

        assertTrue(repository.previewed.isEmpty())
        assertTrue(viewModel.uiState.value.dialog is ProfileManagementDialog.None)
        assertEquals(
            ProfileMutationOperation.DELETE_PROFILE,
            (viewModel.events.first() as ProfileManagementEvent.MutationRejected).operation,
        )
    }

    private fun summary(): List<TimetableProfileSummary> = listOf(
        TimetableProfileSummary(profile, semester, 1, 7, true),
    )

    private fun createViewModel(repository: TimetableProfileRepository): ProfileManagementViewModel =
        ProfileManagementViewModel(
            profileRepository = repository,
            coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            zoneId = ZoneOffset.UTC,
        )

    /** 记录所有调用的内存假仓库。 */
    private class FakeProfileRepository(
        initialSummaries: List<TimetableProfileSummary>,
        initialContext: ActiveTimetableContext,
        semesters: Map<Long, List<Semester>>,
        private val deletionImpact: ProfileDeletionImpact? = null,
        private val pendingPreviews: Iterator<CompletableDeferred<ProfileDeletionImpact?>>? = null,
        private val pendingSemesterSelection: CompletableDeferred<ProfileMutationResult>? = null,
        private val semesterDeletionImpact: SemesterDeletionImpact? = null,
        private val pendingSemesterPreviews: Iterator<CompletableDeferred<SemesterDeletionImpact?>>? = null,
        private val semesterDeletionResults: Iterator<CompletableDeferred<ProfileMutationResult>>? = null,
    ) : TimetableProfileRepository {
        private val profilesFlow = MutableStateFlow(initialSummaries.map(TimetableProfileSummary::profile))
        private val summariesFlow = MutableStateFlow(initialSummaries)
        private val contextFlow = MutableStateFlow<ActiveTimetableContext?>(initialContext)
        private val semesterFlows = semesters.mapValues { MutableStateFlow(it.value) }
        val created = mutableListOf<ProfileCreationRequest>()
        val createdSemesters = mutableListOf<Pair<Long, NewSemesterSpec>>()
        val switched = mutableListOf<Long>()
        val renamed = mutableListOf<Pair<Long, String>>()
        val activeSemesters = mutableListOf<Pair<Long, Long?>>()
        val previewed = mutableListOf<Long>()
        val deleted = mutableListOf<ProfileDeletionImpact>()
        val previewedSemesters = mutableListOf<Pair<Long, Long>>()
        val deletedSemesters = mutableListOf<SemesterDeletionImpact>()

        override fun observeProfiles(): Flow<List<TimetableProfile>> = profilesFlow
        override fun observeActiveContext(): Flow<ActiveTimetableContext?> = contextFlow
        override suspend fun getActiveContext(): ActiveTimetableContext? = contextFlow.value
        override fun observeSemesters(profileId: Long): Flow<List<Semester>> =
            semesterFlows.getValue(profileId)
        override fun observeProfileSummaries(): Flow<List<TimetableProfileSummary>> = summariesFlow
        override suspend fun switch(profileId: Long): ProfileMutationResult {
            switched += profileId
            return ProfileMutationResult.Success(contextFlow.value ?: error("missing context"))
        }
        override suspend fun setActiveSemester(profileId: Long, semesterId: Long?): ProfileMutationResult {
            activeSemesters += profileId to semesterId
            if (pendingSemesterSelection != null) return pendingSemesterSelection.await()
            return ProfileMutationResult.Success(contextFlow.value ?: error("missing context"))
        }
        override suspend fun create(request: ProfileCreationRequest): ProfileMutationResult {
            created += request
            return ProfileMutationResult.Success(contextFlow.value ?: error("missing context"))
        }
        override suspend fun createSemester(
            profileId: Long,
            semester: NewSemesterSpec,
        ): ProfileMutationResult {
            createdSemesters += profileId to semester
            return ProfileMutationResult.Success(contextFlow.value ?: error("missing context"))
        }
        override suspend fun rename(profileId: Long, name: String): ProfileMutationResult {
            renamed += profileId to name
            return ProfileMutationResult.Success(contextFlow.value ?: error("missing context"))
        }
        override suspend fun previewSemesterDeletion(profileId: Long, semesterId: Long): SemesterDeletionImpact? {
            previewedSemesters += profileId to semesterId
            if (pendingSemesterPreviews?.hasNext() == true) return pendingSemesterPreviews.next().await()
            return semesterDeletionImpact?.takeIf { it.profileId == profileId && it.scope.semesterId == semesterId }
        }
        override suspend fun deleteSemester(confirmed: SemesterDeletionImpact): ProfileMutationResult {
            deletedSemesters += confirmed
            val result = requireNotNull(semesterDeletionResults).next().await()
            if (result is ProfileMutationResult.Success) {
                val semesters = semesterFlows.getValue(confirmed.profileId)
                semesters.value = semesters.value.filterNot { it.id == confirmed.scope.semesterId }
            }
            return result
        }
        override suspend fun previewDeletion(profileId: Long): ProfileDeletionImpact? {
            previewed += profileId
            if (pendingPreviews != null) return pendingPreviews.next().await()
            return deletionImpact
        }
        override suspend fun delete(confirmed: ProfileDeletionImpact): ProfileMutationResult {
            deleted += confirmed
            return ProfileMutationResult.Success(contextFlow.value ?: error("missing context"))
        }
    }
}
