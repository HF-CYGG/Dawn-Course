package com.dawncourse.feature.transfer

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnEasedBottomBar
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnListRow
import com.dawncourse.core.ui.components.DawnRadioRow
import com.dawncourse.core.ui.components.DawnSelectionSheet
import com.dawncourse.core.ui.components.DawnRollingNumberText
import com.dawncourse.core.ui.components.DawnSwitchRow
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.rememberListInsets
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.codec.DawnShareCodec
import com.dawncourse.feature.transfer.codec.DawnShareError
import com.dawncourse.feature.transfer.codec.DawnSharePayloads
import com.dawncourse.feature.transfer.codec.DawnShareProtection
import com.dawncourse.feature.transfer.codec.DawnShareType
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

const val TRANSFER_ROUTE = "transfer"
private enum class SourcePicker { PROFILE, SEMESTER }

private data class TransportChoice(
    @param:StringRes val label: Int,
    val icon: ImageVector,
    val tone: DawnGlyphTone,
    val content: @Composable (TransferTransportSession) -> Unit,
    val startReceivingOnSelection: Boolean = false,
)

/** 以对象身份区分同一通道前后的两次会话。 */
private class ActiveTransport(val choice: TransportChoice, val outgoing: TransferPayload?)

/**
 * 普通页统一使用互传顶栏，通道接管整页并处理自身的返回层级。
 *
 * @param entryPoint 页面最初展示的操作，所有入口共用收件预览。
 * @param initialReceiveTransport 仅用于已验证、进程内一次性的调试系统收件会话。
 */
@Composable
fun TransferRoute(
    title: String,
    onExit: () -> Unit,
    source: TransferSource? = null,
    incoming: Uri? = null,
    availability: AvailabilityProfile? = null,
    onOpenAvailability: ((UUID, AvailabilityProfile) -> Unit)? = null,
    modifier: Modifier = Modifier,
    viewModel: TransferViewModel = hiltViewModel(),
    incomingRequestId: String? = null,
    onIncomingApplied: (() -> Unit)? = null,
    initialProfileId: Long? = null,
    fallbackSectionTimes: List<SectionTime> = source?.fallbackSectionTimes.orEmpty(),
    onManageTimetable: (() -> Unit)? = null,
    transportHosts: TransferTransportHosts = TransferTransportHosts(),
    entryPoint: TransferEntryPoint = TransferEntryPoint.HUB,
    initialReceiveTransport: (@Composable (TransferTransportSession) -> Unit)? = null,
    header: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    val applied by viewModel.incomingApplied.collectAsState()
    val notifyApplied by rememberUpdatedState(onIncomingApplied)
    val incomingRequest = remember(incoming, incomingRequestId) {
        incoming?.let { IncomingTransfer(it, incomingRequestId) }
    }
    val context = LocalContext.current
    val chooser = stringResource(R.string.transfer_share_file)
    var type by remember(availability) {
        mutableStateOf(if (availability != null) DawnShareType.AVAILABILITY else DawnShareType.TIMETABLE)
    }
    val defaultProfileId = initialProfileId.takeIf { entryPoint == TransferEntryPoint.SEND }
    var chosenProfileId by rememberSaveable(initialProfileId, entryPoint) {
        mutableStateOf(initialProfileId.takeIf { entryPoint == TransferEntryPoint.HUB })
    }
    var chosenSemesterId by rememberSaveable(initialProfileId, entryPoint) { mutableStateOf<Long?>(null) }
    var picker by remember { mutableStateOf<SourcePicker?>(null) }
    val sourceProfile = state.profiles.firstOrNull { row ->
        when {
            chosenProfileId != null -> row.id == chosenProfileId
            source != null -> row.uuid == source.scope.profileUuid
            else -> row.id == defaultProfileId
        }
    }
    val sourceSemesters = state.sourceSemesters.takeIf { state.sourceSemestersProfileId == sourceProfile?.id }.orEmpty()
    val sourceScope = if (chosenProfileId == null) source?.scope else sourceProfile?.let { profile ->
        sourceSemesters.firstOrNull { it.id == (chosenSemesterId ?: profile.activeSemesterId) && it.profileId == profile.id }
            ?.let { ScheduleScope(profile.uuid, it.id) }
    }
    val zone = source?.deviceZone ?: ZoneId.systemDefault()
    val selectedSource = sourceScope?.let {
        TransferSource(it, source?.referenceDate ?: LocalDate.now(zone), zone, fallbackSectionTimes)
    }
    val snapshot = state.snapshot?.takeIf { it.scope == sourceScope }
    var selection by remember(selectedSource, snapshot) { mutableStateOf(emptySet<Long>()) }
    var includeSchool by remember(sourceScope) { mutableStateOf(false) }
    var schoolName by remember(sourceScope) { mutableStateOf(source?.takeIf { it.scope == sourceScope }?.schoolName.orEmpty()) }
    var hideTeacher by remember { mutableStateOf(false) }
    var hideLocation by remember { mutableStateOf(false) }
    var protectFile by remember { mutableStateOf(false) }
    var askExportPassword by remember { mutableStateOf(false) }
    var outgoing by remember { mutableStateOf<TransferPayload?>(null) }
    var receiveChannels by remember { mutableStateOf(false) }
    var filePickerOpen by rememberSaveable { mutableStateOf(false) }
    var activeTransport by remember {
        mutableStateOf(initialReceiveTransport?.takeIf { entryPoint == TransferEntryPoint.RECEIVE }?.let {
            ActiveTransport(TransportChoice(R.string.transfer_channel_nfc, Icons.Rounded.Nfc, DawnGlyphTone.Teal, it), null)
        })
    }
    var foregroundGeneration by remember { mutableStateOf(0) }
    val channels = remember(transportHosts) {
        listOfNotNull(
            transportHosts.lan?.let {
                TransportChoice(R.string.transfer_channel_lan, Icons.Rounded.Wifi, DawnGlyphTone.Primary, it)
            },
            transportHosts.bluetooth?.let {
                TransportChoice(R.string.transfer_channel_bluetooth, Icons.Rounded.Bluetooth, DawnGlyphTone.Primary, it)
            },
            transportHosts.qr?.let {
                TransportChoice(R.string.transfer_channel_qr, Icons.Rounded.QrCode2, DawnGlyphTone.Amber, it)
            },
            transportHosts.nfc?.let {
                TransportChoice(
                    R.string.transfer_channel_nfc,
                    Icons.Rounded.Nfc,
                    DawnGlyphTone.Teal,
                    it,
                    startReceivingOnSelection = true,
                )
            },
        )
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        filePickerOpen = false
        val current = viewModel.state.value
        if (uri != null && !current.working && !current.committing && !current.awaitingDocument &&
            current.preview == null && !current.needsPassword && activeTransport == null
        ) viewModel.read(uri)
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DawnShareCodec.MIME_TYPE),
        viewModel::saveDocument)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                foregroundGeneration++
                activeTransport = null
                outgoing = null
                askExportPassword = false
                receiveChannels = false
                picker = null
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            foregroundGeneration++
            activeTransport = null
            viewModel.releaseIncomingReceipt()
        }
    }
    if (entryPoint != TransferEntryPoint.RECEIVE) {
        LaunchedEffect(sourceProfile?.id) { viewModel.observeSourceSemesters(sourceProfile?.id) }
        LaunchedEffect(selectedSource) { viewModel.loadSource(selectedSource) }
    }
    LaunchedEffect(incomingRequest, state.preview, state.needsPassword, state.working, state.committing, state.awaitingDocument) {
        if (!state.working && !state.committing && !state.awaitingDocument && state.preview == null && !state.needsPassword) {
            incomingRequest?.let(viewModel::readIncoming)
        }
    }
    LaunchedEffect(incomingRequest, applied, onIncomingApplied != null) {
        val callback = notifyApplied ?: return@LaunchedEffect
        if (incomingRequest != null && applied == incomingRequest && viewModel.consumeIncomingApplied(incomingRequest)) {
            callback()
        }
    }

    val availableTypes = buildList {
        if (snapshot != null) {
            add(DawnShareType.TIMETABLE)
            if (snapshot.courses.isNotEmpty()) add(DawnShareType.SELECTED_COURSES)
            add(DawnShareType.SCHOOL_CONFIG)
        }
        if (availability != null) add(DawnShareType.AVAILABILITY)
    }
    val selected = type.takeIf { it in availableTypes } ?: availableTypes.firstOrNull()
    val preview = state.preview
    val reducedMotion = LocalReducedMotion.current
    val hasExportSelection = selected != DawnShareType.SELECTED_COURSES || selection.isNotEmpty()

    // 出场页仍会绘制，事件触发时以实时状态判断它是否还可以操作。
    fun canUseHome(): Boolean {
        val current = viewModel.state.value
        return current.preview == null && !current.working && !current.committing && !current.needsPassword && !current.awaitingDocument &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && activeTransport == null && !filePickerOpen
    }

    fun openReceiveFile() {
        if (!canUseHome()) return
        receiveChannels = false
        filePickerOpen = true
        open.launch(arrayOf("*/*"))
    }

    fun openReceiveChannel(channel: TransportChoice) {
        if (!canUseHome()) return
        receiveChannels = false
        activeTransport = ActiveTransport(channel, null)
    }

    val schoolAllowed = selected == DawnShareType.TIMETABLE || selected == DawnShareType.SCHOOL_CONFIG
    val validExport = hasExportSelection && (!schoolAllowed || !includeSchool || schoolName.isNotBlank())
    fun startExport(password: CharArray? = null) {
        if (!canUseHome() || selected == null || !validExport) {
            password?.fill('\u0000')
            return
        }
        val generation = foregroundGeneration
        val school = schoolName.trim().takeIf { schoolAllowed && includeSchool }.orEmpty()
        viewModel.prepareExport(selected, school, selection, availability, sourceScope, hideTeacher, hideLocation, password) { prepared ->
            if (foregroundGeneration == generation && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                outgoing = prepared
            }
        }
    }

    if (activeTransport == null) {
        if (receiveChannels) {
            DawnSelectionSheet(stringResource(R.string.transfer_receive_group), onDismissRequest = { receiveChannels = false }) {
                TransferReceiveChoices(
                    channels = channels,
                    enabled = true,
                    onOpenFile = ::openReceiveFile,
                    onOpenChannel = ::openReceiveChannel,
                )
            }
        }
        outgoing?.let { payload ->
            DawnSelectionSheet(stringResource(R.string.transfer_send_channel), onDismissRequest = { outgoing = null }) {
                DawnListRow(
                    title = stringResource(R.string.transfer_share_package),
                    icon = Icons.Rounded.Share,
                    iconTone = DawnGlyphTone.Primary,
                    showArrow = true,
                    onClick = {
                        if (canUseHome()) {
                            outgoing = null
                            viewModel.shareFile(payload) { intent -> context.startActivity(Intent.createChooser(intent, chooser)) }
                        }
                    },
                )
                DawnListRow(
                    title = stringResource(R.string.transfer_save_file),
                    icon = Icons.Rounded.SaveAlt,
                    iconTone = DawnGlyphTone.Teal,
                    showArrow = true,
                    showDivider = true,
                    onClick = {
                        if (canUseHome()) {
                            outgoing = null
                            viewModel.requestSave(payload) { create.launch("DawnCourse${DawnShareCodec.EXTENSION}") }
                        }
                    },
                )
                channels.forEach { channel ->
                    DawnListRow(
                        title = stringResource(channel.label),
                        icon = channel.icon,
                        iconTone = channel.tone,
                        showArrow = true,
                        showDivider = true,
                        onClick = {
                            if (canUseHome()) {
                                // 进入通道前清空待发弹层状态，避免退出通道后弹层复活。
                                outgoing = null
                                activeTransport = ActiveTransport(channel, payload)
                            }
                        },
                    )
                }
            }
        }

        when (picker) {
            SourcePicker.PROFILE -> DawnSelectionSheet(stringResource(R.string.transfer_source_profile), onDismissRequest = { picker = null }) {
                DawnRadioRow(title = stringResource(R.string.transfer_source_active), selected = chosenProfileId == null,
                    onClick = {
                        chosenSemesterId = null
                        chosenProfileId = null
                        picker = null
                    })
                state.profiles.forEach { profile ->
                    DawnRadioRow(title = profile.name, selected = profile.id == chosenProfileId, showDivider = true,
                        onClick = {
                            chosenSemesterId = null
                            chosenProfileId = profile.id
                            picker = null
                        })
                }
            }
            SourcePicker.SEMESTER -> DawnSelectionSheet(stringResource(R.string.transfer_source_semester), onDismissRequest = { picker = null }) {
                sourceSemesters.forEachIndexed { index, semester ->
                    DawnRadioRow(title = semester.name, selected = semester.id == sourceScope?.semesterId, showDivider = index > 0,
                        onClick = {
                            chosenSemesterId = semester.id
                            chosenProfileId = sourceProfile?.id
                            picker = null
                        })
                }
            }
            null -> Unit
        }
        if (preview == null && state.needsPassword) {
            SharePasswordDialog(createPassword = false, working = state.working, error = state.error,
                onDismiss = viewModel::closePasswordPrompt, onConfirm = viewModel::unlock)
        } else if (preview == null && askExportPassword) {
            SharePasswordDialog(createPassword = true, working = false, error = null,
                onDismiss = { askExportPassword = false }, onConfirm = { password ->
                    askExportPassword = false
                    startExport(password)
                })
        }
    }

    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    AnimatedContent(
        targetState = activeTransport,
        modifier = modifier.fillMaxSize(),
        transitionSpec = {
            if (targetState != null) {
                DawnMotionTokens.pagePushEnter(reducedMotion, layoutDirection) togetherWith
                    DawnMotionTokens.pagePushExit(reducedMotion, layoutDirection)
            } else {
                DawnMotionTokens.pagePushPopEnter(reducedMotion, layoutDirection) togetherWith
                    DawnMotionTokens.pagePushPopExit(reducedMotion, layoutDirection)
            }
        },
        label = "transferTransportTransition",
    ) { session ->
        val isCurrentTransport = session === activeTransport
        val transportSemanticModifier = if (isCurrentTransport) Modifier
            else Modifier.clearAndSetSemantics { hideFromAccessibility() }
        if (session != null) {
            fun closeTransport() {
                if (activeTransport === session) activeTransport = null
            }
            BackHandler(enabled = isCurrentTransport, onBack = ::closeTransport)
            val channelSession = remember(session) {
                TransferTransportSession(
                    outgoing = session.outgoing,
                    submit = { bytes, receipt ->
                        val accepted = activeTransport === session && session.outgoing == null &&
                            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                            viewModel.submitReceivedPackage(bytes, receipt)
                        if (accepted) {
                            receiveChannels = false
                            closeTransport()
                        }
                        accepted
                    },
                    close = ::closeTransport,
                    startReceiving = entryPoint == TransferEntryPoint.RECEIVE && session.choice.startReceivingOnSelection,
                    isCurrent = { activeTransport === session },
                )
            }
            Box(transportSemanticModifier.fillMaxSize()) {
                key(session) { session.choice.content(channelSession) }
            }
        } else {
            DawnTopBarScaffold(
                title = when (entryPoint) {
                    TransferEntryPoint.HUB -> title
                    TransferEntryPoint.SEND -> stringResource(R.string.transfer_share_timetable_title)
                    TransferEntryPoint.RECEIVE -> stringResource(R.string.transfer_receive_timetable_title)
                },
                onBack = {
                    val receiving = entryPoint == TransferEntryPoint.RECEIVE && viewModel.state.value.working
                    if (isCurrentTransport && !receiving && !viewModel.closeReceivedContent()) onExit()
                },
                modifier = transportSemanticModifier.fillMaxSize(),
                maxContentWidth = Dp.Infinity,
                applyHorizontalPadding = false,
            ) {
                Column(Modifier.fillMaxSize()) {
                    header()
                    if (entryPoint == TransferEntryPoint.RECEIVE) {
                        BackHandler(
                            enabled = isCurrentTransport && (preview != null || state.needsPassword ||
                                state.working || state.committing),
                        ) { viewModel.closeReceivedContent() }
                    }
                    AnimatedContent(
                        targetState = preview,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentKey = { it?.let { share -> share.packageId to share.digest } },
                        transitionSpec = {
                            if (targetState != null) {
                                DawnMotionTokens.pagePushEnter(reducedMotion, layoutDirection) togetherWith
                                    DawnMotionTokens.pagePushExit(reducedMotion, layoutDirection)
                            } else {
                                DawnMotionTokens.pagePushPopEnter(reducedMotion, layoutDirection) togetherWith
                                    DawnMotionTokens.pagePushPopExit(reducedMotion, layoutDirection)
                            }
                        },
                        label = "transferPreviewTransition",
                    ) { displayedPreview ->
                        val active = isCurrentTransport && displayedPreview === preview
                        val pageModifier = if (active) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
                        if (displayedPreview != null) {
                            TransferImportPreview(
                                state = state,
                                share = displayedPreview,
                                viewModel = viewModel,
                                onOpenAvailability = onOpenAvailability?.let { accept ->
                                    { accept(displayedPreview.packageId, DawnSharePayloads.readAvailability(displayedPreview)) }
                                },
                                active = active,
                                modifier = pageModifier,
                            )
                        } else {
                            val canInteract = { active && canUseHome() }
                            TransferHome(
                                state = state,
                                active = active,
                                entryPoint = entryPoint,
                                receiveChoices = { enabled ->
                                    TransferReceiveChoices(channels, enabled && !filePickerOpen, {
                                        if (canInteract()) openReceiveFile()
                                    }, { channel ->
                                        if (canInteract()) openReceiveChannel(channel)
                                    })
                                },
                                availableTypes = availableTypes,
                                selected = selected,
                                selection = selection,
                                courses = snapshot?.courses.orEmpty(),
                                protectFile = protectFile,
                                sourceProfileName = sourceProfile?.name,
                                sourceSemesterName = snapshot?.semester?.name ?: sourceSemesters.firstOrNull { it.id == sourceScope?.semesterId }?.name,
                                loadingSemesters = sourceProfile != null && state.sourceSemestersProfileId != sourceProfile.id,
                                canSelectSemester = sourceSemesters.isNotEmpty(),
                                canSelectProfile = state.profiles.isNotEmpty(),
                                onSourceProfile = { if (canInteract()) picker = SourcePicker.PROFILE },
                                onSourceSemester = { if (canInteract()) picker = SourcePicker.SEMESTER },
                                onRetry = {
                                    if (canInteract()) {
                                        if (state.sourceSemestersFailed) viewModel.observeSourceSemesters(sourceProfile?.id)
                                        if (state.sourceFailed) viewModel.loadSource(selectedSource)
                                    }
                                },
                                onManageTimetable = onManageTimetable?.let { manage -> { if (canInteract()) manage() } },
                                onReceive = {
                                    if (canInteract()) {
                                        if (channels.isEmpty()) openReceiveFile() else receiveChannels = true
                                    }
                                },
                                onSelectType = { if (canInteract()) type = it },
                                onSelectionChange = {
                                    if (canInteract() && type == DawnShareType.SELECTED_COURSES) selection = it
                                },
                                onProtectFile = { if (canInteract()) protectFile = it },
                                schoolName = schoolName,
                                includeSchool = includeSchool,
                                hideTeacher = hideTeacher,
                                hideLocation = hideLocation,
                                onSchoolName = { if (canInteract()) schoolName = it.take(160) },
                                onIncludeSchool = { if (canInteract()) includeSchool = it },
                                onHideTeacher = { if (canInteract()) hideTeacher = it },
                                onHideLocation = { if (canInteract()) hideLocation = it },
                                validExport = validExport,
                                onUndo = { batchId ->
                                    if (canInteract() && viewModel.state.value.receipt?.batchId == batchId) {
                                        viewModel.undoImport(batchId)
                                    }
                                },
                                onExport = {
                                    if (canInteract() && validExport) {
                                        if (protectFile) askExportPassword = true else startExport()
                                    }
                                },
                                modifier = pageModifier,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 正文居中限宽，只有底栏的 24dp 羽化与列表视口重叠；忙态条叠层淡入淡出避免顶跳。 */
@Composable
internal fun TransferPageWithActions(
    modifier: Modifier,
    active: Boolean,
    showActions: Boolean = true,
    loading: Boolean = false,
    bottomSpacing: Dp = 16.dp,
    content: LazyListScope.() -> Unit,
    actions: @Composable ColumnScope.() -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val listInset = rememberListInsets()
    // 与 DawnEasedBottomBar 的装饰层等高，末项可滚到羽化上方。
    val fadeHeight = 24.dp
    val bottomPadding = bottomSpacing + if (showActions) fadeHeight else 0.dp
    Column(modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.widthIn(max = 632.dp).fillMaxWidth().weight(1f)) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = listInset, end = listInset, top = 8.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                userScrollEnabled = active,
                content = content,
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = loading,
                modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                enter = fadeIn(DawnMotionTokens.quickFloatTween(reducedMotion)),
                exit = fadeOut(DawnMotionTokens.quickFloatTween(reducedMotion)),
            ) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (showActions) {
            DawnEasedBottomBar(
                modifier = Modifier.layout { measurable, constraints ->
                    val overlap = fadeHeight.roundToPx()
                    val bar = measurable.measure(constraints.offset(vertical = overlap))
                    // 父布局只为实色按钮区及剩余系统安全区预留空间。
                    layout(bar.width, bar.height - overlap) { bar.placeRelative(0, -overlap) }
                },
                content = actions,
            )
        }
    }
}

/** 直接收件和原有选择弹层共用方式列表与回调。 */
@Composable
private fun TransferReceiveChoices(
    channels: List<TransportChoice>,
    enabled: Boolean,
    onOpenFile: () -> Unit,
    onOpenChannel: (TransportChoice) -> Unit,
) {
    DawnListRow(
        title = stringResource(R.string.transfer_open_file),
        icon = Icons.Rounded.FolderOpen,
        iconTone = DawnGlyphTone.Teal,
        showArrow = true,
        enabled = enabled,
        onClick = onOpenFile,
    )
    channels.forEach { channel ->
        DawnListRow(
            title = stringResource(channel.label),
            icon = channel.icon,
            iconTone = channel.tone,
            showArrow = true,
            showDivider = true,
            enabled = enabled,
            onClick = { onOpenChannel(channel) },
        )
    }
}

/** 接收、发送内容与文件保护各自成组。 */
@Composable
private fun TransferHome(
    state: TransferState,
    active: Boolean,
    entryPoint: TransferEntryPoint,
    receiveChoices: @Composable (Boolean) -> Unit,
    availableTypes: List<DawnShareType>,
    selected: DawnShareType?,
    selection: Set<Long>,
    courses: List<Course>,
    protectFile: Boolean,
    sourceProfileName: String?,
    sourceSemesterName: String?,
    loadingSemesters: Boolean,
    canSelectSemester: Boolean,
    canSelectProfile: Boolean,
    onSourceProfile: () -> Unit,
    onSourceSemester: () -> Unit,
    onRetry: () -> Unit,
    onManageTimetable: (() -> Unit)?,
    onReceive: () -> Unit,
    onSelectType: (DawnShareType) -> Unit,
    onSelectionChange: (Set<Long>) -> Unit,
    onProtectFile: (Boolean) -> Unit,
    schoolName: String,
    includeSchool: Boolean,
    hideTeacher: Boolean,
    hideLocation: Boolean,
    onSchoolName: (String) -> Unit,
    onIncludeSchool: (Boolean) -> Unit,
    onHideTeacher: (Boolean) -> Unit,
    onHideLocation: (Boolean) -> Unit,
    validExport: Boolean,
    onUndo: (String) -> Unit,
    onExport: () -> Unit,
    modifier: Modifier,
) {
    val enabled = active && !state.working && !state.committing && !state.needsPassword && !state.awaitingDocument
    val exportEnabled = enabled && selected != null && validExport
    TransferPageWithActions(
        modifier = modifier,
        active = active,
        showActions = entryPoint != TransferEntryPoint.RECEIVE,
        loading = state.working || state.readingSource || state.committing,
        content = {
            state.error?.takeUnless { state.needsPassword }?.let { failure ->
                item { DawnInlineBanner(DawnHealthTone.BLOCKED, stringResource(failure.label())) }
            }
            if (state.saved) item {
                DawnInlineBanner(DawnHealthTone.READY, stringResource(R.string.transfer_saved))
            }
            if (state.undone) item {
                DawnInlineBanner(DawnHealthTone.READY, stringResource(R.string.transfer_undo_done))
            }
            state.receipt?.let { receipt ->
                item {
                    DawnInlineBanner(
                        tone = DawnHealthTone.READY,
                        title = stringResource(R.string.transfer_import_done, receipt.addedCourseCount, receipt.removedCourseCount),
                        detail = if (receipt.reusedReceipt) stringResource(R.string.transfer_reused_receipt) else null,
                        actionLabel = if (enabled) stringResource(R.string.transfer_undo) else null,
                        onAction = if (enabled) ({ onUndo(receipt.batchId) }) else null,
                    )
                }
            }
            if (state.importError == ImportFailure.UNDO) item {
                DawnInlineBanner(DawnHealthTone.BLOCKED, stringResource(R.string.transfer_undo_error))
            }
            if (entryPoint == TransferEntryPoint.RECEIVE) item {
                DawnGroupCard(title = stringResource(R.string.transfer_receive_group)) {
                    receiveChoices(enabled)
                }
            }
            if (entryPoint == TransferEntryPoint.RECEIVE) return@TransferPageWithActions
            if (entryPoint == TransferEntryPoint.HUB) item {
                DawnGroupCard(title = stringResource(R.string.transfer_receive_group)) {
                    DawnListRow(
                        title = stringResource(R.string.transfer_receive_package),
                        icon = Icons.Rounded.FileDownload,
                        iconTone = DawnGlyphTone.Teal,
                        glyphSize = 40.dp,
                        showArrow = true,
                        enabled = enabled,
                        onClick = onReceive,
                    )
                }
            }
            item {
                DawnGroupCard(title = stringResource(R.string.transfer_send)) {
                    DawnListRow(
                        title = stringResource(R.string.transfer_source_profile),
                        subtitle = sourceProfileName ?: stringResource(R.string.transfer_source_active),
                        showArrow = true,
                        enabled = enabled && canSelectProfile,
                        onClick = onSourceProfile,
                    )
                    DawnListRow(
                        title = stringResource(R.string.transfer_source_semester),
                        subtitle = sourceSemesterName ?: stringResource(R.string.transfer_choose_semester),
                        showArrow = true,
                        showDivider = true,
                        enabled = enabled && canSelectSemester,
                        onClick = onSourceSemester,
                    )
                    if (state.sourceFailed || state.sourceSemestersFailed) {
                        DawnInlineBanner(
                            DawnHealthTone.BLOCKED,
                            stringResource(R.string.transfer_source_failed),
                            actionLabel = stringResource(R.string.transfer_source_retry),
                            onAction = onRetry,
                            modifier = Modifier.padding(12.dp),
                        )
                    } else if (sourceSemesterName == null && !loadingSemesters && !state.readingSource) {
                        DawnInlineBanner(
                            DawnHealthTone.ATTENTION,
                            stringResource(R.string.transfer_no_source),
                            actionLabel = onManageTimetable?.let { stringResource(R.string.transfer_manage_timetable) },
                            onAction = onManageTimetable,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
            if (selected != null) {
                item {
                    DawnGroupCard(title = stringResource(R.string.transfer_send_content)) {
                        Column(Modifier.fillMaxWidth().selectableGroup()) {
                            availableTypes.forEachIndexed { index, option ->
                                DawnRadioRow(
                                    title = stringResource(option.label()),
                                    subtitle = stringResource(option.description()),
                                    icon = option.icon(),
                                    iconTone = option.tone(),
                                    selected = option == selected,
                                    onClick = { onSelectType(option) },
                                    enabled = enabled,
                                    showDivider = index > 0,
                                )
                                if (option == DawnShareType.SELECTED_COURSES) {
                                    DawnUnfold(expanded = option == selected) {
                                        ExportCourseSelection(
                                            courses = courses,
                                            selection = selection,
                                            enabled = enabled && option == selected,
                                            onSelectionChange = onSelectionChange,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (selected != DawnShareType.AVAILABILITY) item {
                    DawnGroupCard(title = stringResource(R.string.transfer_privacy_group)) {
                        if (selected != DawnShareType.SELECTED_COURSES) {
                            DawnSwitchRow(
                                title = stringResource(R.string.transfer_include_school),
                                checked = includeSchool,
                                onCheckedChange = onIncludeSchool,
                                enabled = enabled,
                            )
                            DawnUnfold(expanded = includeSchool) {
                                OutlinedTextField(
                                    value = schoolName,
                                    onValueChange = onSchoolName,
                                    label = { Text(stringResource(R.string.transfer_school_name)) },
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                                    enabled = enabled && includeSchool,
                                    singleLine = true,
                                )
                            }
                        }
                        if (selected != DawnShareType.SCHOOL_CONFIG) {
                            DawnSwitchRow(
                                title = stringResource(R.string.transfer_hide_teacher),
                                checked = hideTeacher,
                                onCheckedChange = onHideTeacher,
                                enabled = enabled,
                            )
                            DawnSwitchRow(
                                title = stringResource(R.string.transfer_hide_location),
                                checked = hideLocation,
                                onCheckedChange = onHideLocation,
                                enabled = enabled,
                            )
                        }
                    }
                }
                item {
                    DawnGroupCard(title = stringResource(R.string.transfer_protection_group)) {
                        DawnSwitchRow(
                            title = stringResource(R.string.transfer_protect_file),
                            subtitle = stringResource(R.string.transfer_protect_detail),
                            icon = Icons.Rounded.Lock,
                            iconTone = if (protectFile) DawnGlyphTone.Amber else DawnGlyphTone.Neutral,
                            checked = protectFile,
                            onCheckedChange = onProtectFile,
                            enabled = enabled,
                        )
                        DawnUnfold(expanded = protectFile) {
                            Text(
                                stringResource(R.string.transfer_protect_hint),
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item {
                    Text(
                        stringResource(R.string.transfer_privacy_detail),
                        modifier = Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) {
        TransferExportButton(
            working = state.preparingExport,
            enabled = exportEnabled,
            onClick = onExport,
            modifier = Modifier.widthIn(max = 632.dp).fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 48.dp),
        )
    }
}

/** 大课表只测量可见选课行，导出按钮始终位于外层滚动区之外。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportCourseSelection(
    courses: List<Course>,
    selection: Set<Long>,
    enabled: Boolean,
    onSelectionChange: (Set<Long>) -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    val resources = LocalResources.current
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Column {
            FlowRow(
                modifier = Modifier.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall),
                    color = surfaces.inset,
                    contentColor = surfaces.onSurface,
                ) {
                    DawnRollingNumberText(
                        value = selection.size,
                        format = { resources.getString(R.string.transfer_selection_count, it, courses.size) },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = surfaces.onSurface,
                    )
                }
                TextButton(
                    onClick = { onSelectionChange(courses.mapTo(mutableSetOf()) { it.id }) },
                    enabled = enabled && selection.size < courses.size,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.transfer_select_all)) }
                TextButton(
                    onClick = { onSelectionChange(emptySet()) },
                    enabled = enabled && selection.isNotEmpty(),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.transfer_clear_selection)) }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp), userScrollEnabled = enabled) {
                items(courses, key = { it.id }) { course ->
                    TransferCourseCheckbox(
                        title = course.name,
                        subtitle = transferCourseSubtitle(
                            course.dayOfWeek, course.startSection, course.duration, course.teacher, course.location,
                        ),
                        checked = course.id in selection,
                        enabled = enabled,
                    ) { checked ->
                        onSelectionChange(if (checked) selection + course.id else selection - course.id)
                    }
                }
            }
        }
    }
}

/** 主次按钮共享按压反馈与忙态文案，仍保留各自的 Material 层级。 */
@Composable
private fun TransferExportButton(
    working: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val source = remember { MutableInteractionSource() }
    val buttonModifier = modifier.pressScale(source, enabled = enabled, pressedScale = 0.97f)
    Button(onClick = onClick, modifier = buttonModifier, enabled = enabled, interactionSource = source) {
        TransferExportLabel(Icons.AutoMirrored.Rounded.Send, R.string.transfer_send_package, working)
    }
}

/** 标签切换只做短淡入淡出，辅助服务只读取当前标签。 */
@Composable
private fun TransferExportLabel(icon: ImageVector, @StringRes label: Int, working: Boolean) {
    val reducedMotion = LocalReducedMotion.current
    AnimatedContent(
        targetState = working,
        transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(reducedMotion) },
        label = "transferExportLabel",
    ) { busy ->
        val semantics = if (busy == working) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
        Row(modifier = semantics, verticalAlignment = Alignment.CenterVertically) {
            if (busy && !reducedMotion) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.size(8.dp))
            Text(stringResource(if (busy) R.string.transfer_packaging else label))
        }
    }
}

/** 文件类型沿用现有可用性条件，图标及描述仅解释本次载荷范围。 */
@StringRes
private fun DawnShareType.description(): Int = when (this) {
    DawnShareType.TIMETABLE -> R.string.transfer_full_timetable_detail
    DawnShareType.SELECTED_COURSES -> R.string.transfer_courses_only_detail
    DawnShareType.SCHOOL_CONFIG -> R.string.transfer_school_config_detail
    DawnShareType.AVAILABILITY -> R.string.transfer_availability_detail
}

private fun DawnShareType.icon(): ImageVector = when (this) {
    DawnShareType.TIMETABLE -> Icons.Rounded.CalendarMonth
    DawnShareType.SELECTED_COURSES -> Icons.Rounded.Checklist
    DawnShareType.SCHOOL_CONFIG -> Icons.Rounded.School
    DawnShareType.AVAILABILITY -> Icons.Rounded.EventAvailable
}

private fun DawnShareType.tone(): DawnGlyphTone = when (this) {
    DawnShareType.TIMETABLE -> DawnGlyphTone.Primary
    DawnShareType.SELECTED_COURSES -> DawnGlyphTone.Teal
    DawnShareType.SCHOOL_CONFIG -> DawnGlyphTone.Tertiary
    DawnShareType.AVAILABILITY -> DawnGlyphTone.Amber
}

@Composable
private fun SharePasswordDialog(
    createPassword: Boolean,
    working: Boolean,
    error: DawnShareError?,
    onDismiss: () -> Unit,
    onConfirm: (CharArray) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    val entriesMatch = !createPassword || password == repeated
    val valid = password.isNotEmpty() && (!createPassword || password.length >= DawnShareProtection.MIN_PASSWORD_LENGTH)
    val dismiss = {
        password = ""
        repeated = ""
        onDismiss()
    }
    DawnActionDialog(
        onDismissRequest = dismiss,
        title = stringResource(if (createPassword) R.string.transfer_protect_file else R.string.transfer_unlock_file),
        isSaving = working,
        securePolicy = SecureFlagPolicy.SecureOn,
        actions = { enabled ->
            OutlinedButton(onClick = dismiss, enabled = enabled) { Text(stringResource(R.string.transfer_cancel)) }
            Button(onClick = {
                val characters = password.toCharArray()
                password = ""
                repeated = ""
                onConfirm(characters)
            }, enabled = enabled && valid && entriesMatch) {
                Text(stringResource(if (createPassword) R.string.transfer_use_password else R.string.transfer_unlock))
            }
        },
    ) {
        if (error != null) Text(stringResource(error.label()), color = MaterialTheme.colorScheme.error)
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        SharePasswordField(
            label = stringResource(R.string.transfer_password),
            value = password,
            onValueChange = { password = it },
            working = working,
        )
        if (createPassword) {
            SharePasswordField(
                label = stringResource(R.string.transfer_repeat_password),
                value = repeated,
                onValueChange = { repeated = it },
                working = working,
                isError = repeated.isNotEmpty() && !entriesMatch,
            )
            Text(
                stringResource(R.string.transfer_password_length, DawnShareProtection.MIN_PASSWORD_LENGTH,
                    DawnShareProtection.MAX_PASSWORD_LENGTH),
                style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (repeated.isNotEmpty() && !entriesMatch) {
                Text(stringResource(R.string.transfer_password_mismatch), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** 显隐仅保存于弹窗组合内，密码值和 CharArray 仍由原有提交/擦除链持有。 */
@Composable
private fun SharePasswordField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    working: Boolean,
    isError: Boolean = false,
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(working) { if (working) visible = false }
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= DawnShareProtection.MAX_PASSWORD_LENGTH) onValueChange(it) },
        modifier = Modifier.fillMaxWidth(),
        enabled = !working,
        label = { Text(label) },
        isError = isError,
        singleLine = true,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        visualTransformation = if (visible && !working) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }, enabled = !working) {
                Icon(
                    if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = stringResource(
                        if (visible) R.string.transfer_hide_password else R.string.transfer_show_password,
                        label,
                    ),
                )
            }
        },
    )
}

@StringRes
internal fun DawnShareType.label(): Int = when (this) {
    DawnShareType.TIMETABLE -> R.string.transfer_full_timetable
    DawnShareType.SELECTED_COURSES -> R.string.transfer_selected_courses
    DawnShareType.SCHOOL_CONFIG -> R.string.transfer_school_config
    DawnShareType.AVAILABILITY -> R.string.transfer_availability
}

@StringRes
private fun DawnShareError.label(): Int = when (this) {
    DawnShareError.INVALID -> R.string.transfer_invalid_file
    DawnShareError.UNSUPPORTED_VERSION -> R.string.transfer_unsupported_version
    DawnShareError.TOO_LARGE -> R.string.transfer_too_large
    DawnShareError.INTEGRITY -> R.string.transfer_integrity_failed
    DawnShareError.FILE_IO -> R.string.transfer_file_error
    DawnShareError.PROTECTION_AUTH -> R.string.transfer_password_failed
    DawnShareError.PROTECTION_UNAVAILABLE -> R.string.transfer_protection_unavailable
}
