package com.dawncourse.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.get
import androidx.navigation.navArgument
import com.dawncourse.app.schedule.AvailabilityScheduleChanges
import com.dawncourse.app.schedule.EduSyncAppEffects
import com.dawncourse.app.schedule.EduSyncNoticeLink
import com.dawncourse.core.domain.availability.Availability
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.edusync.EduSyncRepository
import com.dawncourse.core.domain.edusync.EduSyncRun
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.edusync.EduSyncTarget
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnToolsAppearance
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.feedback.DawnFeedbackController
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.theme.DawnPageTransitionType
import com.dawncourse.core.ui.theme.rememberListInsets
import com.dawncourse.feature.alarm.SmartAlarmController
import com.dawncourse.feature.alarm.SmartAlarmRoute
import com.dawncourse.feature.availability.AvailabilityMember
import com.dawncourse.feature.availability.AvailabilityRoute
import com.dawncourse.feature.availability.AvailabilitySource
import com.dawncourse.feature.edusync.EduSyncRoute
import com.dawncourse.feature.settings.EduAccountBindingSheet
import com.dawncourse.feature.timetable.CourseDetailSheet
import com.dawncourse.feature.transfer.TransferEntryPoint
import com.dawncourse.feature.transfer.TransferRoute
import com.dawncourse.feature.transfer.TransferSource
import com.dawncourse.feature.transfer.TransferTransportHosts
import com.dawncourse.feature.transfer.codec.DawnShareCodec
import com.dawncourse.feature.transfer.transport.ble.DawnBleTransport
import com.dawncourse.feature.transfer.transport.lan.DawnLanTransport
import com.dawncourse.feature.transfer.transport.nfc.DawnNfcArrival
import com.dawncourse.feature.transfer.transport.nfc.DawnNfcHandoff
import com.dawncourse.feature.transfer.transport.nfc.DawnNfcTransport
import com.dawncourse.feature.transfer.transport.qr.DawnQrTransport
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 动画已交付，或原组合已销毁后重新进入，才允许原课程条目自行退出。 */
internal fun isEduCourseCloseReady(delivered: Boolean, closing: Boolean, reentered: Boolean): Boolean =
    delivered || (closing && reentered)

/** 只观察活动学期的现有教务绑定，切换作用域时先清空上一条流的结果。 */
@Composable
internal fun observeActiveEduSyncTarget(
    scope: ScheduleScope?,
    provider: SyncProviderType?,
    repository: () -> EduSyncRepository,
): EduSyncTarget? = key(scope, provider) {
    val targetFlow = remember {
        if (scope != null && provider != null && (provider == SyncProviderType.ZF || provider == SyncProviderType.QIDI)) {
            repository().observeActiveTarget(scope, provider).catch { failure ->
                if (failure is CancellationException || failure !is Exception) throw failure
                emit(null)
            }
        } else flowOf(null)
    }
    val target by targetFlow.collectAsStateWithLifecycle(initialValue = null)
    target?.takeIf { it.scope == scope }
}

/** 活着的导航会话只保留已确认的忙闲交换结果，不持久化外部文件或同学数据。 */
internal class DawnToolsSession {
    var members by mutableStateOf<List<AvailabilityMember>>(emptyList())
    var shared by mutableStateOf<AvailabilityProfile?>(null)

    /** 仅当前调试收件目的地持有，禁止写入导航参数或保存状态。 */
    var desktopNfcArrival: DawnNfcArrival? = null
}

internal const val TIMETABLE_SEND_ROUTE = "timetable_share"
internal const val TIMETABLE_RECEIVE_ROUTE = "timetable_receive"
internal const val DESKTOP_NFC_RECEIVE_ROUTE = "$TIMETABLE_RECEIVE_ROUTE?desktop=true"
internal const val SMART_ALARM_ROUTE = "smart_alarm"

/** 只有设置首页打开闹钟时才标记来源，用于选择该边的预测返回规格。 */
internal const val SMART_ALARM_FROM_SETTINGS_HOME_ARG = "fromSettingsHome"

/** 按既有目的地 ID 携带来源入栈，保留旧版保存条目的路由身份。 */
internal fun NavHostController.openSmartAlarmFromSettingsHome() {
    navigate(
        graph[SMART_ALARM_ROUTE].id,
        Bundle().apply { putBoolean(SMART_ALARM_FROM_SETTINGS_HOME_ARG, true) },
    )
}

/** 只使用触发时已确认的课表。没有课表上下文时沿用首次导入的入口。 */
internal fun timetableImportRoute(timetable: ActiveTimetableContext?): String =
    timetable?.profile?.id?.takeIf { it > 0L }?.let { "import?targetProfileId=$it" } ?: "import"

/** 一起保存课表身份及其当前学期，避免目的地重新取到另一套活动课表。 */
internal fun timetableShareRoute(timetable: ActiveTimetableContext?): String {
    val current = timetable ?: return TIMETABLE_SEND_ROUTE
    val profile = current.profile.takeIf { it.id > 0L } ?: return TIMETABLE_SEND_ROUTE
    val scope = current.scopeOrNull() ?: return "$TIMETABLE_SEND_ROUTE?profileId=${profile.id}"
    return "$TIMETABLE_SEND_ROUTE?profileId=${profile.id}&profileUuid=${Uri.encode(scope.profileUuid)}&semesterId=${scope.semesterId}"
}

/** 工具目的地的导航模板。 */
private enum class DawnToolDestination(val route: String) {
    Landing("dawn_tools"),
    SmartAlarm(SMART_ALARM_ROUTE),
    TransferHub("transfer_hub?profileId={profileId}"),
    TimetableSend("$TIMETABLE_SEND_ROUTE?profileId={profileId}&profileUuid={profileUuid}&semesterId={semesterId}"),
    TimetableReceive("$TIMETABLE_RECEIVE_ROUTE?desktop={desktop}"),
    TransferPreview("transfer_preview/{requestId}"),
    Collaboration("collaborate_hub"),
    AvailabilitySend("availability_send"),
    AvailabilityReceive("availability_receive"),
    EduSyncCenter("edu_sync_center?fromSyncBackup={fromSyncBackup}"),
    EduNotification("edu_notification/{runId}"),
    EduCourse("edu_course/{profile}/{semester}/{course}"),
}

/** 同时接受导航模板与实际路径。共享课表与互传预览只接受已注册的参数形状。 */
internal fun resolvePageTransitionType(route: String?): DawnPageTransitionType {
    val isModal = when (route?.substringBefore('?')) {
        "import", "profile_import", "course_editor", TIMETABLE_SEND_ROUTE, TIMETABLE_RECEIVE_ROUTE -> true
        else -> route == "shared_timetable/{requestId}" ||
            route == "transfer_preview/{requestId}" ||
            route?.takeIf { it.startsWith("shared_timetable/") || it.startsWith("transfer_preview/") }
                ?.substringAfter('/')?.toLongOrNull()?.let { it > 0 } == true
    }
    return if (isModal) DawnPageTransitionType.MODAL_RISE else DawnPageTransitionType.SPATIAL_PUSH
}

/** 外观作用域覆盖目的地内的页面、顶栏和回退状态。 */
private fun NavGraphBuilder.toolDestination(
    destination: DawnToolDestination,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable (NavBackStackEntry) -> Unit,
) {
    livePage(destination.route, arguments = arguments) { entry ->
        DawnToolsAppearance { content(entry) }
    }
}

/** 向现有 App NavHost 注册工具目的地，不创建第二个导航栈。 */
internal fun NavGraphBuilder.registerNextStageDestinations(
    navController: NavHostController,
    context: Context,
    feedback: DawnFeedbackController,
    timetable: () -> ActiveTimetableContext?,
    fallbackSectionTimes: () -> List<SectionTime>,
    scheduleSnapshots: () -> ScheduleSnapshotRepository,
    eduSync: () -> EduSyncRepository,
    eduEffects: () -> EduSyncAppEffects,
    sharedTimetableRequests: SharedTimetableRequests,
    session: DawnToolsSession,
    boundProvider: @Composable () -> SyncProviderType?,
    transferTransportHosts: TransferTransportHosts = TransferTransportHosts(
        lan = { DawnLanTransport(it) },
        bluetooth = { DawnBleTransport(it) },
        qr = { DawnQrTransport(it) },
        nfc = { DawnNfcTransport(it) },
    ),
) {
    fun activeTransferSource(): TransferSource? {
        val scope = timetable()?.scopeOrNull() ?: return null
        val zone = ZoneId.systemDefault()
        return TransferSource(scope, LocalDate.now(zone), zone, fallbackSectionTimes())
    }

    fun acceptAvailability(packageId: UUID, model: AvailabilityProfile) {
        val id = packageId.toString()
        val known = session.members.find { it.id == id }
        if (known == null && session.members.size >= Availability.MAX_MEMBERS - 1) {
            feedback.showToast(context.getString(R.string.next_stage_availability_limit), FeedbackKind.WARNING)
            return
        }
        val label = known?.name ?: context.getString(R.string.next_stage_availability_member, session.members.size + 1)
        val member = AvailabilityMember(id, label, model)
        session.members = if (known == null) session.members + member
        else session.members.map { if (it.id == id) member else it }
        navController.navigate("collaborate_hub") { launchSingleTop = true }
    }

    toolDestination(DawnToolDestination.Landing) {
        val active = timetable()
        val label = active?.let { current ->
            current.semester?.let { semester ->
                stringResource(R.string.next_stage_tools_timetable_label, current.profile.name, semester.name)
            }
        }
        DawnToolsLanding(
            timetableLabel = label,
            loadedPeerCount = session.members.size,
            onBack = { navController.popBackStack() },
            onTransfer = { navController.navigate("transfer_hub") },
            onCollaboration = { navController.navigate("collaborate_hub") },
            onAlarm = { navController.navigate(SMART_ALARM_ROUTE) },
            onEduSync = { navController.navigate("edu_sync_center") },
            onManageTimetable = { navController.navigate("profile_manager") },
        )
    }
    toolDestination(
        DawnToolDestination.SmartAlarm,
        arguments = listOf(navArgument(SMART_ALARM_FROM_SETTINGS_HOME_ARG) {
            type = NavType.BoolType
            defaultValue = false
        }),
    ) {
        val scope = timetable()?.scopeOrNull()
        if (scope == null) {
            ScopedToolMessage(
                stringResource(R.string.next_stage_alarm),
                stringResource(R.string.next_stage_select_semester),
                cardTitle = stringResource(R.string.next_stage_tools_no_semester_title),
                actionLabel = stringResource(R.string.next_stage_tools_manage_timetable),
                onAction = { navController.navigate("profile_manager") },
                onBack = { navController.popBackStack() },
            )
        } else {
            val controller = remember {
                SmartAlarmController(context.applicationContext, scheduleSnapshots())
            }
            SmartAlarmRoute(controller, scope, ZoneId.systemDefault(), fallbackSectionTimes()) {
                navController.popBackStack()
            }
        }
    }
    toolDestination(
        DawnToolDestination.TransferHub,
        arguments = listOf(navArgument("profileId") { type = NavType.LongType; defaultValue = 0L }),
    ) { entry ->
        val profileId = entry.arguments?.getLong("profileId")?.takeIf { it > 0L }
        TransferRoute(
            title = stringResource(R.string.next_stage_transfer),
            onExit = { navController.popBackStack() },
            source = activeTransferSource(),
            initialProfileId = profileId,
            fallbackSectionTimes = fallbackSectionTimes(),
            onManageTimetable = { navController.navigate("profile_manager") },
            transportHosts = transferTransportHosts,
            onOpenAvailability = { id, availability -> acceptAvailability(id, availability) },
        )
    }
    toolDestination(
        DawnToolDestination.TimetableSend,
        arguments = listOf(
            navArgument("profileId") { type = NavType.LongType; defaultValue = 0L },
            navArgument("profileUuid") { type = NavType.StringType; nullable = true; defaultValue = null },
            navArgument("semesterId") { type = NavType.LongType; defaultValue = 0L },
        ),
    ) { entry ->
        val profileId = entry.arguments?.getLong("profileId")?.takeIf { it > 0L }
        val profileUuid = entry.arguments?.getString("profileUuid")?.takeIf(String::isNotBlank)
        val semesterId = entry.arguments?.getLong("semesterId")?.takeIf { it > 0L }
        val sectionTimes = fallbackSectionTimes()
        val source = if (profileId != null && profileUuid != null && semesterId != null) {
            val zone = ZoneId.systemDefault()
            TransferSource(ScheduleScope(profileUuid, semesterId), LocalDate.now(zone), zone, sectionTimes)
        } else null
        TransferRoute(
            title = stringResource(R.string.next_stage_transfer),
            onExit = { if (navController.currentBackStackEntry == entry) navController.popBackStack() },
            source = source,
            initialProfileId = profileId,
            fallbackSectionTimes = sectionTimes,
            onManageTimetable = { navController.navigate("profile_manager") },
            transportHosts = transferTransportHosts,
            entryPoint = TransferEntryPoint.SEND,
        )
    }
    toolDestination(
        DawnToolDestination.TimetableReceive,
        arguments = listOf(navArgument("desktop") { type = NavType.BoolType; defaultValue = false }),
    ) { entry ->
        val arrival = remember(entry) {
            session.desktopNfcArrival.takeIf { BuildConfig.DEBUG && entry.arguments?.getBoolean("desktop") == true }
        }
        if (arrival != null) DisposableEffect(arrival) {
            onDispose {
                DawnNfcHandoff.discard(arrival)
                if (session.desktopNfcArrival === arrival) session.desktopNfcArrival = null
            }
        }
        TransferRoute(
            title = stringResource(R.string.next_stage_transfer),
            onExit = { if (navController.currentBackStackEntry == entry) navController.popBackStack() },
            transportHosts = transferTransportHosts,
            entryPoint = TransferEntryPoint.RECEIVE,
            initialReceiveTransport = if (arrival != null) {
                { channelSession -> DawnNfcTransport(channelSession, systemArrival = arrival) }
            } else null,
            onOpenAvailability = { id, availability -> acceptAvailability(id, availability) },
        )
    }
    toolDestination(
        DawnToolDestination.TransferPreview,
        arguments = listOf(navArgument("requestId") { type = NavType.LongType }),
    ) { entry ->
        val id = entry.arguments?.getLong("requestId")
        val request = sharedTimetableRequests.pending.firstOrNull { it.id == id }
        val uri = request?.intent?.data
        var readable by remember(request) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(request) {
            if (uri != null && request?.applied == false) readable = sharedTimetableRequests.canRead(uri)
        }
        val reselect = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
            if (id != null && selected != null) sharedTimetableRequests.replaceFile(id, selected)
        }
        val close = {
            id?.let(sharedTimetableRequests::consume)
            navController.popBackStack()
            Unit
        }
        BackHandler(onBack = close)
        TransferRoute(
            title = stringResource(R.string.next_stage_transfer),
            onExit = close,
            source = activeTransferSource(),
            incoming = uri.takeIf { request?.applied == false && readable == true },
            incomingRequestId = request?.id?.toString(),
            onIncomingApplied = request?.let { item -> { sharedTimetableRequests.markApplied(item.id) } },
            fallbackSectionTimes = fallbackSectionTimes(),
            onManageTimetable = { navController.navigate("profile_manager") },
            transportHosts = transferTransportHosts,
            onOpenAvailability = { packageId, model ->
                close()
                acceptAvailability(packageId, model)
            },
            header = {
                val noticeModifier = Modifier.padding(horizontal = rememberListInsets()).padding(top = 16.dp, bottom = 8.dp)
                val expired = request == null || uri == null || readable == false
                if (request?.applied == true) {
                    DawnInlineBanner(
                        tone = DawnHealthTone.READY,
                        title = stringResource(R.string.next_stage_share_applied),
                        modifier = noticeModifier,
                    )
                } else if (expired || readable == null) {
                    DawnInlineBanner(
                        tone = if (expired) DawnHealthTone.BLOCKED else DawnHealthTone.ATTENTION,
                        title = stringResource(if (expired) R.string.next_stage_share_expired else R.string.next_stage_share_checking),
                        actionLabel = if (expired && request != null) stringResource(R.string.next_stage_share_reselect) else null,
                        onAction = if (expired && request != null) {
                            { reselect.launch(arrayOf(DawnShareCodec.MIME_TYPE, "application/octet-stream")) }
                        } else null,
                        modifier = noticeModifier,
                    )
                }
            },
        )
    }

    toolDestination(DawnToolDestination.Collaboration) {
        val zone = ZoneId.systemDefault()
        val scope = timetable()?.scopeOrNull()
        val title = stringResource(R.string.next_stage_collaboration_title)
        val close: () -> Unit = { navController.popBackStack() }
        if (scope == null) {
            DawnTopBarScaffold(title, onBack = close, maxContentWidth = 840.dp) {
                ScopedToolMessageContent(
                    message = stringResource(R.string.next_stage_select_semester),
                    onBack = close,
                    cardTitle = stringResource(R.string.next_stage_tools_no_semester_title),
                    actionLabel = stringResource(R.string.next_stage_tools_manage_timetable),
                    onAction = { navController.navigate("profile_manager") },
                )
            }
        } else {
            val source = remember(scope, zone, fallbackSectionTimes()) {
                val first = LocalDate.now(zone)
                AvailabilitySource(
                    scope, first, first.plusDays(6), zone, fallbackSectionTimes(),
                    Instant.now().plus(7, ChronoUnit.DAYS),
                )
            }
            var revision by remember(scope) { mutableLongStateOf(0L) }
            LaunchedEffect(scope) {
                AvailabilityScheduleChanges.invalidations.collect {
                    if (it == scope) revision++
                }
            }
            DawnTopBarScaffold(
                title, onBack = close, maxContentWidth = 840.dp, applyHorizontalPadding = false,
            ) {
                key(revision) {
                    AvailabilityRoute(
                        source, session.members,
                        onAddMember = { navController.navigate("availability_receive") },
                        onShare = {
                            session.shared = it
                            navController.navigate("availability_send")
                        },
                    )
                }
            }
        }
    }
    toolDestination(DawnToolDestination.AvailabilitySend) {
        val close = {
            session.shared = null
            navController.popBackStack()
            Unit
        }
        BackHandler(onBack = close)
        TransferRoute(
            title = stringResource(R.string.next_stage_transfer),
            onExit = close,
            source = activeTransferSource(),
            availability = session.shared,
            fallbackSectionTimes = fallbackSectionTimes(),
            onManageTimetable = { navController.navigate("profile_manager") },
            transportHosts = transferTransportHosts,
            onOpenAvailability = { packageId, model ->
                close()
                acceptAvailability(packageId, model)
            },
        )
    }
    toolDestination(DawnToolDestination.AvailabilityReceive) {
        TransferRoute(
            title = stringResource(R.string.next_stage_transfer),
            onExit = { navController.popBackStack() },
            source = activeTransferSource(),
            fallbackSectionTimes = fallbackSectionTimes(),
            onManageTimetable = { navController.navigate("profile_manager") },
            transportHosts = transferTransportHosts,
            onOpenAvailability = { packageId, model ->
                navController.popBackStack()
                acceptAvailability(packageId, model)
            },
        )
    }
    toolDestination(
        DawnToolDestination.EduSyncCenter,
        arguments = listOf(navArgument("fromSyncBackup") { type = NavType.BoolType; defaultValue = false }),
    ) { entry ->
        val provider = boundProvider()
        val activeTimetable = timetable()
        val activeScope = activeTimetable?.scopeOrNull()
        val activeProfile = activeTimetable?.profile?.uuid
        val activeProfileId = activeTimetable?.profile?.id
        val target = observeActiveEduSyncTarget(activeScope, provider, eduSync)
        val work = androidx.compose.runtime.rememberCoroutineScope()
        var showBinding by remember(activeProfileId, activeProfile, activeScope) { mutableStateOf(false) }
        val bindingFocus = remember(activeProfileId, activeProfile, activeScope) { FocusRequester() }
        val ownsRoute = { navController.currentBackStackEntry?.id == entry.id }
        val legacy: () -> Unit = {
            if (ownsRoute()) {
                if (provider == SyncProviderType.QIDI || provider == SyncProviderType.ZF) {
                    navController.navigate("zf_sync?provider=${provider.name}")
                } else {
                    navController.navigate("import")
                }
            }
        }
        key(activeProfile, activeScope, provider, target) {
            EduSyncRoute(
                // 可见导入页自带预览与确认。它未签发 EduSyncJobs 所需的远端学期凭据。
                target = target,
                provider = provider,
                hasAuthorizedForegroundEntry = false,
                onBack = { if (ownsRoute()) navController.popBackStack() },
                onOpenSourceHelp = { if (ownsRoute()) navController.navigate("import") },
                onOpenLegacyForeground = legacy,
                onOpenAuthorization = { run ->
                    work.launch {
                        runSuspendCatching { eduSync().reportStage(run.id, EduSyncState.CANCELED).getOrThrow() }
                            .onSuccess { legacy() }
                    }
                },
                onCourseDetails = { scope, courseId ->
                    if (ownsRoute() && scope == timetable()?.scopeOrNull()) navController.navigate(
                        "edu_course/${android.net.Uri.encode(scope.profileUuid)}/${scope.semesterId}/$courseId",
                    )
                },
                onNotificationDetails = { run ->
                    if (ownsRoute() && run.lease.target.scope == timetable()?.scopeOrNull() &&
                        run.invalidation == null && run.committedRevision != null
                    ) {
                        navController.navigate("edu_notification/${run.id}")
                    }
                },
                onCommitted = { run ->
                    work.launch { runSuspendCatching { eduEffects().onCommitted(run) } }
                },
                onOpenBinding = if (provider == null || provider == SyncProviderType.ZF || provider == SyncProviderType.QIDI) {
                    {
                        val current = timetable()
                        if (ownsRoute() && current != null && current.profile.id == activeProfileId &&
                            current.profile.uuid == activeProfile &&
                            current.scopeOrNull() == activeScope
                        ) showBinding = true
                    }
                } else null,
                bindingFocusRequester = bindingFocus,
            )
        }
        // 凭据写入可能先更新提供者，再送达成功回执。抽屉随实际档案和学期存续。
        if (showBinding && ownsRoute()) key(activeProfileId, activeProfile, activeScope) {
            EduAccountBindingSheet(
                onDismiss = { showBinding = false },
                returnFocusRequester = bindingFocus,
            )
        }
    }

    toolDestination(
        DawnToolDestination.EduNotification,
        arguments = listOf(navArgument("runId") { type = NavType.StringType }),
    ) { entry ->
        val id = entry.arguments?.getString("runId")?.takeIf(EduSyncNoticeLink::isRunId)
        var run by remember(id) { mutableStateOf<EduSyncRun?>(null) }
        LaunchedEffect(id) {
            run = id?.let {
                runSuspendCatching {
                    withContext(Dispatchers.IO) {
                        val completed = eduSync().readRun(it) ?: return@withContext null
                        if (completed.invalidation != null) return@withContext null
                        val revision = completed.committedRevision ?: return@withContext null
                        val zone = ZoneId.systemDefault()
                        val date = LocalDate.now(zone)
                        val snapshot = scheduleSnapshots().readSnapshot(
                            completed.lease.target.scope, date, date, zone, fallbackSectionTimes(),
                        ).getOrThrow()
                        completed.takeIf { revision.generation == snapshot.revision.generation }
                    }
                }.getOrNull()
            }
        }
        val current = run
        ScopedToolMessage(
            stringResource(R.string.next_stage_edu_changes),
            if (current == null) stringResource(R.string.next_stage_edu_run_missing)
            else stringResource(R.string.next_stage_edu_changed_count, current.appliedCount),
            onBack = { navController.popBackStack() },
        )
    }
    toolDestination(
        DawnToolDestination.EduCourse,
        arguments = listOf(navArgument("profile") { type = NavType.StringType },
            navArgument("semester") { type = NavType.LongType }, navArgument("course") { type = NavType.LongType }),
    ) { entry ->
        val topEntry by navController.currentBackStackEntryAsState()
        val closeKey = "eduCourseCloseRequested"
        val closingKey = "eduCourseClosing"
        val entryState = remember(entry.id) { entry.savedStateHandle }
        val closeDelivered by remember(entryState) { entryState.getStateFlow(closeKey, false) }.collectAsState()
        // 只有新组合继承已接受的关闭才跳过抽屉。原组合仍等待退出动画完成。
        val reenteredClosing = remember(entry.id) { entryState.get<Boolean>(closingKey) == true }
        val closing by remember(entryState) { entryState.getStateFlow(closingKey, false) }.collectAsState()
        val closeReady = isEduCourseCloseReady(closeDelivered, closing, reenteredClosing)
        val closeIfTop: (Boolean) -> Unit = { ready ->
            if (ready && navController.currentBackStackEntry?.id == entry.id) {
                navController.popBackStack()
            }
        }
        val requestClose: () -> Unit = {
            // 抽屉完成隐藏时可能已被分享页覆盖，关闭请求随原条目保留。
            entryState[closeKey] = true
            closeIfTop(true)
        }
        LaunchedEffect(entry.id, topEntry?.id, closeReady) {
            closeIfTop(closeReady)
        }
        if (closeReady) return@toolDestination

        val scope = timetable()?.scopeOrNull()?.takeIf {
            it.profileUuid == entry.arguments?.getString("profile") && it.semesterId == entry.arguments?.getLong("semester")
        }
        val courseId = entry.arguments?.getLong("course")
        var course by remember(scope, courseId) { mutableStateOf<com.dawncourse.core.domain.model.Course?>(null) }
        var loaded by remember(scope, courseId) { mutableStateOf(false) }
        LaunchedEffect(scope, courseId) {
            if (scope != null && courseId != null) {
                course = runSuspendCatching {
                    withContext(Dispatchers.IO) {
                        val zone = ZoneId.systemDefault()
                        val date = LocalDate.now(zone)
                        scheduleSnapshots().readSnapshot(scope, date, date, zone, fallbackSectionTimes())
                            .getOrThrow().courses.firstOrNull { it.id == courseId }
                    }
                }.getOrNull()
            } else {
                course = null
            }
            loaded = true
        }
        val found = course
        when {
            found != null -> {
                CourseDetailSheet(
                    found,
                    onDismissRequest = requestClose,
                    onEditClick = {},
                    onRescheduleClick = {},
                    onUndoRescheduleClick = {},
                    onDeleteClick = {},
                    readOnly = true,
                    onCloseIntentChanged = { entryState[closingKey] = it },
                )
            }
            !loaded -> {
                // 首帧异步读取课程期间保持空壳，避免闪现“课程不可用”错误提示。
                Spacer(Modifier.fillMaxSize())
            }
            else -> {
                ScopedToolMessage(
                    stringResource(R.string.next_stage_edu_sync),
                    stringResource(R.string.widget_course_unavailable),
                    onBack = requestClose,
                )
            }
        }
    }
}

/** 窄窗口及放大字体时保留同一个入口，给顶栏标题留出空间。 */
