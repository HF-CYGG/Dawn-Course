package com.dawncourse.feature.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import com.dawncourse.core.ui.feedback.DawnHoldConfirmSheet
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dawncourse.core.ui.components.AnimatedDropdownMenu
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnDialogAction
import com.dawncourse.core.ui.components.DawnDialogActionKind
import com.dawncourse.core.ui.components.DawnDialogActions
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.ZoneId

/**
 * 独立多课表管理页面。
 *
 * 导航由 app 注入回调，feature 不持有具体导航控制器；导入回调始终携带目标 Profile ID。
 */
@Composable
fun ProfileManagementScreen(
    onBackClick: () -> Unit,
    onImport: (Long) -> Unit,
    viewModel: ProfileManagementViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current

    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.events.collect { event ->
            val message = when (event) {
                ProfileManagementEvent.LoadFailed -> resources.getString(R.string.profile_management_load_failed)
                is ProfileManagementEvent.FormRejected -> resources.getString(event.error.stringResourceId())
                is ProfileManagementEvent.MutationInconsistent ->
                    resources.getString(R.string.profile_management_inconsistent_state)
                is ProfileManagementEvent.MutationRejected -> {
                    if (event.operation == ProfileMutationOperation.DELETE_SEMESTER) return@collect
                    resources.getString(event.operation.failureStringResourceId())
                }
                is ProfileManagementEvent.MutationSucceeded -> resources.getString(
                    event.operation.successStringResourceId(),
                    event.label.orEmpty(),
                )
            }
            snackbarHostState.showSnackbar(message)
        }
    }

    ProfileManagementContent(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onBackClick = onBackClick,
        onImport = onImport,
        onCreateProfile = viewModel::openCreateDialog,
        onSwitchProfile = viewModel::switchProfile,
        onOpenRename = viewModel::openRenameDialog,
        onOpenSemesterPicker = viewModel::openSemesterPicker,
        onOpenCreateSemester = viewModel::openCreateSemesterDialog,
        onRequestDeletion = viewModel::requestDeletion,
        onDismissDialog = viewModel::dismissDialog,
        onUpdateCreateDraft = viewModel::updateCreateDraft,
        onConfirmCreate = viewModel::createProfile,
        onConfirmRename = viewModel::renameProfile,
        onSetActiveSemester = viewModel::setActiveSemester,
        onCreateSemester = viewModel::createSemester,
        onConfirmDeletion = viewModel::confirmDeletion,
        onRequestSemesterDeletion = viewModel::requestSemesterDeletion,
        onConfirmSemesterDeletion = viewModel::confirmSemesterDeletion,
    )
}

/** 无 ViewModel 的可预览/可测试页面内容。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileManagementContent(
    uiState: ProfileManagementUiState,
    snackbarHostState: SnackbarHostState,
    onBackClick: () -> Unit,
    onImport: (Long) -> Unit,
    onCreateProfile: () -> Unit,
    onSwitchProfile: (Long) -> Unit,
    onOpenRename: (Long, String) -> Unit,
    onOpenSemesterPicker: (Long) -> Unit,
    onOpenCreateSemester: (Long) -> Unit,
    onRequestDeletion: (Long) -> Unit,
    onDismissDialog: () -> Unit,
    onUpdateCreateDraft: (ProfileCreationDraft) -> Unit,
    onConfirmCreate: () -> Unit,
    onConfirmRename: (Long, String) -> Unit,
    onSetActiveSemester: (Long, Long) -> Unit,
    onCreateSemester: (Long, String, String, String) -> Unit,
    onConfirmDeletion: () -> Unit,
    onRequestSemesterDeletion: (Long, Long) -> Unit,
    onConfirmSemesterDeletion: (SemesterDeletion.Confirmation) -> Unit,
) {
    val surfaces = rememberDawnSurfacePalette()
    val reducedMotion = LocalReducedMotion.current
    val itemFade = if (reducedMotion) tween<Float>(DawnMotionTokens.DURATION_REDUCED_MS)
    else DawnMotionTokens.snappySpring<Float>()
    Scaffold(
        modifier = Modifier.testTag(ProfileManagementTestTags.SCREEN),
        containerColor = surfaces.pageBackground,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.profile_management_title)) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.profile_management_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = surfaces.pageBackground,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (uiState.canMutate) {
                FloatingActionButton(
                    onClick = onCreateProfile,
                    modifier = Modifier.testTag(ProfileManagementTestTags.CREATE_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.profile_management_create),
                    )
                }
            }
        },
    ) { paddingValues ->
        when {
            uiState.isLoading -> Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.profile_management_loading))
                }
            }

            uiState.hasLoadError -> Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.profile_management_load_failed))
            }

            uiState.profiles.isEmpty() -> Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.profile_management_empty))
            }

            else -> Box(
                modifier = Modifier.fillMaxSize().padding(paddingValues),
                contentAlignment = Alignment.TopCenter,
            ) {
                LazyColumn(
                    modifier = Modifier.widthIn(max = 600.dp).fillMaxSize()
                        .testTag(ProfileManagementTestTags.PROFILE_LIST),
                    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "switch_hint") {
                        Text(
                            text = stringResource(R.string.profile_management_switch_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(uiState.profiles, key = ProfileRowUiModel::id) { profile ->
                        ProfileCard(
                            profile = profile,
                            canDelete = uiState.profiles.size > 1,
                            isMutating = uiState.isMutating,
                            onSwitch = { onSwitchProfile(profile.id) },
                            onRename = { onOpenRename(profile.id, profile.name) },
                            onSelectSemester = { onOpenSemesterPicker(profile.id) },
                            onCreateSemester = { onOpenCreateSemester(profile.id) },
                            onImport = { onImport(profile.id) },
                            onDelete = { onRequestDeletion(profile.id) },
                            modifier = Modifier.animateItem(
                                fadeInSpec = itemFade,
                                placementSpec = if (reducedMotion) null else DawnMotionTokens.smoothSpring(),
                                fadeOutSpec = itemFade,
                            ),
                        )
                    }
                }
            }
        }
    }

    ProfileManagementDialogs(
        uiState = uiState,
        onDismiss = onDismissDialog,
        onUpdateCreateDraft = onUpdateCreateDraft,
        onConfirmCreate = onConfirmCreate,
        onConfirmRename = onConfirmRename,
        onOpenCreateSemester = onOpenCreateSemester,
        onSetActiveSemester = onSetActiveSemester,
        onCreateSemester = onCreateSemester,
        onConfirmDeletion = onConfirmDeletion,
        onRequestSemesterDeletion = onRequestSemesterDeletion,
        onConfirmSemesterDeletion = onConfirmSemesterDeletion,
    )
}

/** 单套课表卡片及其作用域内操作。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileCard(
    profile: ProfileRowUiModel,
    canDelete: Boolean,
    isMutating: Boolean,
    onSwitch: () -> Unit,
    onRename: () -> Unit,
    onSelectSemester: () -> Unit,
    onCreateSemester: () -> Unit,
    onImport: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val reducedMotion = LocalReducedMotion.current
    val colorMotion = if (reducedMotion) snap<Color>() else tween<Color>(DawnMotionTokens.DURATION_QUICK_MS)
    val background by animateColorAsState(
        if (profile.isActive) colors.primaryContainer.copy(alpha = 0.38f).compositeOver(surfaces.cardBackground)
        else surfaces.cardBackground,
        animationSpec = colorMotion,
        label = "ProfileBackground",
    )
    val borderColor by animateColorAsState(
        if (profile.isActive) colors.primary.copy(alpha = 0.45f) else surfaces.cardBorder,
        animationSpec = colorMotion,
        label = "ProfileBorder",
    )
    val markColor by animateColorAsState(
        if (profile.isActive) colors.primary else colors.primary.copy(alpha = 0f),
        animationSpec = colorMotion,
        label = "ProfileIndicator",
    )
    LaunchedEffect(isMutating) {
        if (isMutating) menuExpanded = false
    }
    Surface(
        onClick = onSwitch,
        enabled = !isMutating,
        modifier = modifier
            .fillMaxWidth()
            .pressScale(interactionSource, enabled = !isMutating, pressedScale = 0.975f)
            .semantics { selected = profile.isActive }
            .testTag(ProfileManagementTestTags.profile(profile.id)),
        color = background,
        contentColor = colors.onSurface,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        border = if (profile.isActive) BorderStroke(1.2.dp, borderColor) else dawnCardBorder(borderColor),
        interactionSource = interactionSource,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.width(4.dp).height(32.dp).background(markColor, RoundedCornerShape(4.dp)))
                Column(modifier = Modifier.weight(1f)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        AnimatedVisibility(
                            visible = profile.isActive,
                            enter = fadeIn(tween(if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else 200)),
                            exit = fadeOut(tween(if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else 120)),
                        ) {
                            DawnStatusPill(
                                text = stringResource(R.string.profile_management_current),
                                containerColor = colors.primaryContainer,
                                contentColor = colors.onPrimaryContainer,
                            )
                        }
                    }
                    Text(
                        text = profile.activeSemesterName
                            ?: stringResource(R.string.profile_management_no_semester),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    profile.courseCount?.let { courseCount ->
                        Text(
                            text = stringResource(R.string.profile_management_course_count, courseCount),
                            style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }, enabled = !isMutating) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = stringResource(
                                R.string.profile_management_more_actions,
                                profile.name,
                            ),
                        )
                    }
                    AnimatedDropdownMenu(
                        expanded = menuExpanded && !isMutating,
                        onDismissRequest = { menuExpanded = false },
                        transformOrigin = TransformOrigin(0.92f, 0f),
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.profile_management_rename)) },
                            enabled = !isMutating,
                            onClick = { menuExpanded = false; onRename() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.profile_management_select_semester)) },
                            enabled = !isMutating,
                            onClick = { menuExpanded = false; onSelectSemester() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.profile_management_create_semester)) },
                            enabled = !isMutating,
                            onClick = { menuExpanded = false; onCreateSemester() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.profile_management_delete)) },
                            leadingIcon = { Icon(Icons.Default.DeleteForever, contentDescription = null) },
                            enabled = canDelete && !isMutating,
                            onClick = { menuExpanded = false; onDelete() },
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = profile.isEmptyProfile,
                enter = settingsExpand(reducedMotion),
                exit = settingsCollapse(reducedMotion),
            ) {
                Column {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = surfaces.divider)
                    Text(
                        text = stringResource(R.string.profile_management_semester_empty),
                        modifier = Modifier.testTag(ProfileManagementTestTags.EMPTY_SEMESTER),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        OutlinedButton(
                            onClick = onCreateSemester,
                            enabled = !isMutating && profile.isEmptyProfile,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.profile_management_create_semester)) }
                        Button(
                            onClick = onImport,
                            enabled = !isMutating && profile.isEmptyProfile,
                            modifier = Modifier.heightIn(min = 48.dp)
                                .testTag(ProfileManagementTestTags.import(profile.id)),
                        ) { Text(stringResource(R.string.profile_management_import)) }
                    }
                }
            }
        }
    }
}

/** 设置表单共用条件区动效，减弱动画时仅进行短淡入淡出。 */
internal fun settingsExpand(reducedMotion: Boolean) = if (reducedMotion) {
    fadeIn(tween(DawnMotionTokens.DURATION_REDUCED_MS))
} else {
    expandVertically(DawnMotionTokens.smoothSpring()) + fadeIn(tween(200, delayMillis = 40))
}

internal fun settingsCollapse(reducedMotion: Boolean) = if (reducedMotion) {
    fadeOut(tween(DawnMotionTokens.DURATION_REDUCED_MS))
} else {
    shrinkVertically(DawnMotionTokens.snappySpring()) + fadeOut(tween(120))
}

/** 根据 ViewModel 对话框状态展示创建、重命名、学期选择和删除确认。 */
@Composable
private fun ProfileManagementDialogs(
    uiState: ProfileManagementUiState,
    onDismiss: () -> Unit,
    onUpdateCreateDraft: (ProfileCreationDraft) -> Unit,
    onConfirmCreate: () -> Unit,
    onConfirmRename: (Long, String) -> Unit,
    onOpenCreateSemester: (Long) -> Unit,
    onSetActiveSemester: (Long, Long) -> Unit,
    onCreateSemester: (Long, String, String, String) -> Unit,
    onConfirmDeletion: () -> Unit,
    onRequestSemesterDeletion: (Long, Long) -> Unit,
    onConfirmSemesterDeletion: (SemesterDeletion.Confirmation) -> Unit,
) {
    when (val dialog = uiState.dialog) {
        ProfileManagementDialog.None -> Unit
        is ProfileManagementDialog.Create -> CreateProfileDialog(
            draft = dialog.draft,
            activeProfileId = uiState.activeProfileId,
            isMutating = uiState.isMutating,
            onDismiss = onDismiss,
            onDraftChange = onUpdateCreateDraft,
            onConfirm = onConfirmCreate,
        )
        is ProfileManagementDialog.Rename -> RenameProfileDialog(
            dialog = dialog,
            isMutating = uiState.isMutating,
            onDismiss = onDismiss,
            onConfirm = onConfirmRename,
        )
        is ProfileManagementDialog.SemesterPicker -> SemesterPickerDialog(
            dialog = dialog,
            semesters = uiState.semestersByProfile[dialog.profileId].orEmpty(),
            isMutating = uiState.isMutating,
            canMutate = uiState.canMutate,
            onDismiss = onDismiss,
            onCreateSemester = onOpenCreateSemester,
            onSelect = onSetActiveSemester,
            onRequestDeletion = onRequestSemesterDeletion,
            onConfirmDeletion = onConfirmSemesterDeletion,
        )
        is ProfileManagementDialog.CreateSemester -> CreateSemesterDialog(
            profileId = dialog.profileId,
            isMutating = uiState.isMutating,
            onDismiss = onDismiss,
            onConfirm = onCreateSemester,
        )
        is ProfileManagementDialog.DeletePreviewLoading -> DawnActionDialog(
            onDismissRequest = onDismiss,
            title = stringResource(R.string.profile_management_delete_title),
            actions = { enabled ->
                TextButton(onClick = onDismiss, enabled = enabled) {
                    Text(stringResource(R.string.profile_management_cancel))
                }
            },
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        is ProfileManagementDialog.DeleteConfirmation -> DeleteConfirmationDialog(
            impact = dialog.impact,
            canConfirmDeletion = uiState.canConfirmDeletion,
            isMutating = uiState.isMutating,
            onDismiss = onDismiss,
            onConfirm = onConfirmDeletion,
        )
    }
}

/** 三模式新建课表表单。 */
@Composable
private fun CreateProfileDialog(
    draft: ProfileCreationDraft,
    activeProfileId: Long?,
    isMutating: Boolean,
    onDismiss: () -> Unit,
    onDraftChange: (ProfileCreationDraft) -> Unit,
    onConfirm: () -> Unit,
) {
    // 错误只属于本次提交的草稿及复制来源，切换输入或来源后清除。
    val cloneSourceId = activeProfileId.takeIf { draft.mode == ProfileCreationMode.CLONE_CURRENT }
    var formError by remember(draft, cloneSourceId) { mutableStateOf<ProfileFormError?>(null) }
    DawnFormSheet(
        modifier = Modifier.testTag(ProfileManagementTestTags.CREATE_DIALOG),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.profile_management_create),
        error = formError?.let { stringResource(it.stringResourceId()) },
        isSaving = isMutating,
        actions = { enabled ->
            ProfileFormActions(
                confirmLabel = R.string.profile_management_confirm_create,
                onDismiss = onDismiss,
                onConfirm = {
                    val error = validateProfileForm {
                        (draft.buildRequest(cloneSourceId, ZoneId.systemDefault()) as? ProfileCreationBuildResult.Error)
                            ?.error
                    }
                    formError = error
                    if (error == null) onConfirm()
                },
                enabled = enabled,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.selectableGroup()) {
                ProfileCreationMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected = draft.mode == mode,
                            enabled = !isMutating,
                            role = Role.RadioButton,
                            onClick = { onDraftChange(draft.copy(mode = mode)) },
                        ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = draft.mode == mode, onClick = null, enabled = !isMutating)
                        Text(stringResource(mode.stringResourceId()))
                    }
                }
            }
            OutlinedTextField(
                value = draft.profileName,
                onValueChange = { onDraftChange(draft.copy(profileName = it)) },
                label = { Text(stringResource(R.string.profile_management_profile_name)) },
                enabled = !isMutating,
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            val reducedMotion = LocalReducedMotion.current
            AnimatedVisibility(
                visible = draft.mode == ProfileCreationMode.WITH_SEMESTER,
                enter = settingsExpand(reducedMotion),
                exit = settingsCollapse(reducedMotion),
            ) {
                SemesterFields(
                    name = draft.semesterName,
                    date = draft.startDate,
                    weekCount = draft.weekCount,
                    enabled = !isMutating,
                    onNameChange = { onDraftChange(draft.copy(semesterName = it)) },
                    onDateChange = { onDraftChange(draft.copy(startDate = it)) },
                    onWeekCountChange = { onDraftChange(draft.copy(weekCount = it)) },
                )
            }
        }
    }
}

/** Profile 重命名弹窗。 */
@Composable
private fun RenameProfileDialog(
    dialog: ProfileManagementDialog.Rename,
    isMutating: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Long, String) -> Unit,
) {
    var name by remember(dialog.profileId) { mutableStateOf(dialog.currentName) }
    DawnActionDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.profile_management_rename),
        isSaving = isMutating,
        footer = { enabled ->
            DawnDialogActions(
                actions = listOf(
                    DawnDialogAction(
                        stringResource(R.string.profile_management_cancel), onDismiss, DawnDialogActionKind.Cancel,
                    ),
                    DawnDialogAction(
                        label = stringResource(R.string.profile_management_confirm_rename),
                        onClick = { onConfirm(dialog.profileId, name) },
                        enabled = name.isNotBlank(),
                    ),
                ),
                actionsEnabled = enabled,
            )
        },
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.profile_management_profile_name)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !isMutating,
            shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            singleLine = true,
        )
    }
}

/** 管理指定课表的学期，删除确认返回时保留过滤和滚动位置。 */
@Composable
private fun SemesterPickerDialog(
    dialog: ProfileManagementDialog.SemesterPicker,
    semesters: List<ProfileSemesterUiModel>,
    isMutating: Boolean,
    canMutate: Boolean,
    onDismiss: () -> Unit,
    onCreateSemester: (Long) -> Unit,
    onSelect: (Long, Long) -> Unit,
    onRequestDeletion: (Long, Long) -> Unit,
    onConfirmDeletion: (SemesterDeletion.Confirmation) -> Unit,
) {
    val profileId = dialog.profileId
    var query by remember(profileId) { mutableStateOf("") }
    val listState = rememberLazyListState(semesters.indexOfFirst { it.isActive }.coerceAtLeast(0))
    val deletion = dialog.deletion
    if (deletion != null) {
        // NOTE: 预览到达时保留原窗口，让已经开始的返回退场仍能完成回调。
        SemesterDeletionDialog(
            deletion = deletion,
            isMutating = isMutating,
            canMutate = canMutate,
            onDismiss = onDismiss,
            onConfirm = onConfirmDeletion,
        )
        return
    }
    val filtered = remember(semesters, query) { semesters.filter { it.name.contains(query.trim(), ignoreCase = true) } }
    DawnFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.profile_management_manage_semesters),
        isSaving = isMutating,
        scrollContent = false,
        actions = { enabled ->
            ProfileFormActions(
                R.string.profile_management_create_semester, onDismiss, { onCreateSemester(profileId) }, enabled,
                cancelLabel = R.string.profile_management_close,
                confirmEnabled = canMutate,
            )
        },
    ) {
        val surfaces = rememberDawnSettingsSurfacePalette()
        val scheme = MaterialTheme.colorScheme
        val reducedMotion = LocalReducedMotion.current
        if (dialog.deletionFailed) {
            Text(
                text = stringResource(R.string.profile_management_failure_delete_semester),
                color = scheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (semesters.isNotEmpty() && (semesters.size >= 8 || query.isNotEmpty())) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.storage_search_semesters)) },
                enabled = !isMutating,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (filtered.isEmpty()) {
            val message = if (semesters.isEmpty()) R.string.profile_management_semester_empty else R.string.storage_no_semester_matches
            Text(stringResource(message))
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).selectableGroup(),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { it.id }) { semester ->
                    val date = semesterDateLabel(semester.startDate)
                    Surface(
                        modifier = if (reducedMotion) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().animateItem(),
                        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                        color = surfaces.card,
                        contentColor = surfaces.onSurface,
                    ) {
                        Row(
                            modifier = Modifier.padding(end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).selectable(
                                    selected = semester.isActive,
                                    enabled = canMutate,
                                    role = Role.RadioButton,
                                    onClick = { onSelect(profileId, semester.id) },
                                ).padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(semester.name)
                                    Text(
                                        date,
                                        style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                if (semester.isActive) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = scheme.primary)
                                }
                            }
                            IconButton(
                                onClick = { onRequestDeletion(profileId, semester.id) },
                                enabled = canMutate,
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    Icons.Default.DeleteForever,
                                    contentDescription = stringResource(
                                        R.string.profile_management_delete_semester_action,
                                        semester.name,
                                        date,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 预览加载与确认共用窗口，退场或提交期间沿用弹窗的输入拦截。 */
@Composable
private fun SemesterDeletionDialog(
    deletion: SemesterDeletion,
    isMutating: Boolean,
    canMutate: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (SemesterDeletion.Confirmation) -> Unit,
) {
    val confirmation = deletion as? SemesterDeletion.Confirmation
    val impact = confirmation?.impact
    DawnHoldConfirmSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.profile_management_delete_semester_title),
        message = if (impact == null) stringResource(R.string.profile_management_loading) else stringResource(
            R.string.profile_management_delete_semester_warning,
            impact.profileName, impact.semesterName, semesterDateLabel(impact.semesterStartDate), impact.courseCount,
        ),
        holdLabel = stringResource(R.string.sheets_v2_delete_hold),
        targetKey = deletion,
        isBusy = isMutating,
        confirmEnabled = confirmation != null && canMutate,
        onConfirm = { confirmation?.let(onConfirm) },
    ) {
        if (impact == null) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else if (impact.isActive) {
            val fallback = impact.fallbackSemester
            Text(
                if (fallback == null) stringResource(R.string.profile_management_delete_semester_no_fallback)
                else stringResource(R.string.profile_management_delete_semester_fallback, fallback.name, semesterDateLabel(fallback.startDate)),
                style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            )
        }
    }
}

@Composable
private fun semesterDateLabel(startDate: Long): String {
    val locale = LocalResources.current.configuration.locales[0]
    val zoneId = ZoneId.systemDefault()
    return remember(startDate, locale, zoneId) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            .format(Instant.ofEpochMilli(startDate).atZone(zoneId).toLocalDate())
    }
}

/** 在指定 Profile 内创建并激活一个新学期。 */
@Composable
private fun CreateSemesterDialog(
    profileId: Long,
    isMutating: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Long, String, String, String) -> Unit,
) {
    var draft by remember(profileId) { mutableStateOf(SemesterCreationDraft("", "", "20")) }
    var formError by remember(profileId) { mutableStateOf<ProfileFormError?>(null) }
    // 输入变化时同步清除旧错误，重组前再次提交也会校验最新草稿。
    val updateDraft: (SemesterCreationDraft) -> Unit = { updated ->
        if (updated != draft) {
            draft = updated
            formError = null
        }
    }
    DawnFormSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.profile_management_create_semester),
        error = formError?.let { stringResource(it.stringResourceId()) },
        isSaving = isMutating,
        actions = { enabled ->
            ProfileFormActions(
                confirmLabel = R.string.profile_management_confirm_create,
                onDismiss = onDismiss,
                onConfirm = {
                    val submittedDraft = draft
                    val error = validateProfileForm {
                        (submittedDraft.buildSpec(ZoneId.systemDefault()) as? SemesterCreationBuildResult.Error)?.error
                    }
                    formError = error
                    if (error == null) {
                        onConfirm(
                            profileId, submittedDraft.semesterName, submittedDraft.startDate, submittedDraft.weekCount,
                        )
                    }
                },
                enabled = enabled,
            )
        },
    ) {
        SemesterFields(
            name = draft.semesterName,
            date = draft.startDate,
            weekCount = draft.weekCount,
            enabled = !isMutating,
            onNameChange = { updateDraft(draft.copy(semesterName = it)) },
            onDateChange = { updateDraft(draft.copy(startDate = it)) },
            onWeekCountChange = { updateDraft(draft.copy(weekCount = it)) },
        )
    }
}

/** 可解析但超出时间戳范围的日期也在当前表单内提示。 */
private inline fun validateProfileForm(validation: () -> ProfileFormError?): ProfileFormError? = try {
    validation()
} catch (_: ArithmeticException) {
    ProfileFormError.INVALID_DATE
}

/** 新建与学期选择共用固定操作区，提交时跟随 ViewModel 的忙碌状态。 */
@Composable
private fun ProfileFormActions(
    @StringRes confirmLabel: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    enabled: Boolean,
    @StringRes cancelLabel: Int = R.string.profile_management_cancel,
    confirmEnabled: Boolean = true,
) {
    DawnDialogActions(
        listOf(
            DawnDialogAction(stringResource(cancelLabel), onDismiss, DawnDialogActionKind.Cancel),
            DawnDialogAction(stringResource(confirmLabel), onConfirm, enabled = confirmEnabled),
        ),
        actionsEnabled = enabled,
    )
}

/** 复用的新学期基础字段。 */
@Composable
private fun SemesterFields(
    name: String,
    date: String,
    weekCount: String,
    enabled: Boolean,
    onNameChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onWeekCountChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = onNameChange,
            label = { Text(stringResource(R.string.profile_management_semester_name)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            singleLine = true,
        )
        SettingsDateTextField(
            value = date,
            label = stringResource(R.string.profile_management_start_date),
            onValueChange = onDateChange,
            enabled = enabled,
        )
        OutlinedTextField(
            value = weekCount,
            onValueChange = onWeekCountChange,
            label = { Text(stringResource(R.string.profile_management_week_count)) },
            textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            singleLine = true,
        )
    }
}

/** 永久删除二次确认，完整展示真实影响计数。 */
@Composable
private fun DeleteConfirmationDialog(
    impact: ProfileDeletionImpactUiModel,
    canConfirmDeletion: Boolean,
    isMutating: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val surfaces = rememberDawnSurfacePalette()
    DawnActionDialog(
        modifier = Modifier.testTag(ProfileManagementTestTags.DELETE_DIALOG),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.profile_management_delete_title),
        isSaving = isMutating,
        footer = { enabled ->
            DawnDialogActions(
                actions = listOf(
                    DawnDialogAction(
                        stringResource(R.string.profile_management_cancel), onDismiss, DawnDialogActionKind.Cancel,
                    ),
                    DawnDialogAction(
                        label = stringResource(R.string.profile_management_delete_confirm),
                        onClick = onConfirm,
                        kind = DawnDialogActionKind.Destructive,
                        enabled = canConfirmDeletion,
                    ),
                ),
                actionsEnabled = enabled,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.profile_management_delete_warning))
            Column(
                modifier = Modifier.fillMaxWidth()
                    .background(surfaces.cardMutedBackground, RoundedCornerShape(DawnDesignTokens.RadiusMedium))
                    .padding(12.dp),
            ) {
                val rows = listOf(
                    stringResource(R.string.profile_management_delete_profile, impact.profileName),
                    stringResource(R.string.profile_management_delete_semesters, impact.semesterCount),
                    stringResource(R.string.profile_management_delete_courses, impact.courseCount),
                    stringResource(R.string.profile_management_delete_bindings, impact.sourceBindingCount),
                    stringResource(R.string.profile_management_delete_accounts, impact.credentialCount),
                )
                rows.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(color = surfaces.divider)
                    Text(
                        row,
                        modifier = Modifier.padding(vertical = 6.dp),
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    )
                }
            }
        }
    }
}

/** 创建模式对应的本地化名称。 */
@StringRes
private fun ProfileCreationMode.stringResourceId(): Int = when (this) {
    ProfileCreationMode.EMPTY -> R.string.profile_management_create_mode_empty
    ProfileCreationMode.WITH_SEMESTER -> R.string.profile_management_create_mode_semester
    ProfileCreationMode.CLONE_CURRENT -> R.string.profile_management_create_mode_clone
}

/** 表单错误对应的本地化文案。 */
@StringRes
private fun ProfileFormError.stringResourceId(): Int = when (this) {
    ProfileFormError.EMPTY_PROFILE_NAME -> R.string.profile_management_error_empty_profile_name
    ProfileFormError.EMPTY_SEMESTER_NAME -> R.string.profile_management_error_empty_semester_name
    ProfileFormError.INVALID_DATE -> R.string.profile_management_error_invalid_date
    ProfileFormError.INVALID_WEEK_COUNT -> R.string.profile_management_error_invalid_week_count
    ProfileFormError.NO_CLONE_SOURCE -> R.string.profile_management_error_no_clone_source
}

/** 成功事件对应的本地化 Snackbar。 */
@StringRes
private fun ProfileMutationOperation.successStringResourceId(): Int = when (this) {
    ProfileMutationOperation.CREATE_PROFILE -> R.string.profile_management_success_create
    ProfileMutationOperation.SWITCH_PROFILE -> R.string.profile_management_success_switch
    ProfileMutationOperation.RENAME_PROFILE -> R.string.profile_management_success_rename
    ProfileMutationOperation.SET_ACTIVE_SEMESTER -> R.string.profile_management_success_set_semester
    ProfileMutationOperation.CREATE_SEMESTER -> R.string.profile_management_success_create_semester
    ProfileMutationOperation.DELETE_SEMESTER -> R.string.profile_management_success_delete_semester
    ProfileMutationOperation.DELETE_PROFILE -> R.string.profile_management_success_delete
    ProfileMutationOperation.PREVIEW_DELETION -> R.string.profile_management_success_preview
}

/** 失败事件对应的本地化 Snackbar。 */
@StringRes
private fun ProfileMutationOperation.failureStringResourceId(): Int = when (this) {
    ProfileMutationOperation.CREATE_PROFILE -> R.string.profile_management_failure_create
    ProfileMutationOperation.SWITCH_PROFILE -> R.string.profile_management_failure_switch
    ProfileMutationOperation.RENAME_PROFILE -> R.string.profile_management_failure_rename
    ProfileMutationOperation.SET_ACTIVE_SEMESTER -> R.string.profile_management_failure_set_semester
    ProfileMutationOperation.CREATE_SEMESTER -> R.string.profile_management_failure_create_semester
    ProfileMutationOperation.DELETE_SEMESTER -> R.string.profile_management_failure_delete_semester
    ProfileMutationOperation.DELETE_PROFILE -> R.string.profile_management_failure_delete
    ProfileMutationOperation.PREVIEW_DELETION -> R.string.profile_management_failure_preview
}
