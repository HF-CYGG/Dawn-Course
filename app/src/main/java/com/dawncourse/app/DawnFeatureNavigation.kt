package com.dawncourse.app

import com.dawncourse.feature.alarm.SmartAlarmRoute
import com.dawncourse.feature.alarm.SmartAlarmController
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.dawncourse.app.schedule.AvailabilityScheduleChanges
import com.dawncourse.core.domain.availability.Availability
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnToolsAppearance
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.feedback.DawnFeedbackController
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.theme.DawnPageTransitionType
import com.dawncourse.core.ui.theme.rememberListInsets
import com.dawncourse.feature.availability.AvailabilityMember
import com.dawncourse.feature.availability.AvailabilityRoute
import com.dawncourse.feature.availability.AvailabilitySource
import com.dawncourse.feature.transfer.TransferRoute
import com.dawncourse.feature.transfer.TransferSource
import com.dawncourse.feature.transfer.TransferTransportHosts
import com.dawncourse.feature.transfer.codec.DawnShareCodec
import com.dawncourse.feature.transfer.transport.ble.DawnBleTransport
import com.dawncourse.feature.transfer.transport.lan.DawnLanTransport
import com.dawncourse.feature.transfer.transport.nfc.DawnNfcTransport
import com.dawncourse.feature.transfer.transport.qr.DawnQrTransport
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.launch

internal class DawnToolsSession {
    var members by mutableStateOf<List<AvailabilityMember>>(emptyList())
    var shared by mutableStateOf<AvailabilityProfile?>(null)
}

/** 工具目的地的导航模板。 */
private enum class DawnToolDestination(val route: String) {
    Landing("dawn_tools"),
    SmartAlarm("smart_alarm"),
    TransferHub("transfer_hub?profileId={profileId}"),
    TransferPreview("transfer_preview/{requestId}"),
    Collaboration("collaborate_hub"),
    AvailabilitySend("availability_send"),
    AvailabilityReceive("availability_receive"),
}

/** 同时接受导航模板与实际路径。共享课表与互传预览只接受已注册的参数形状。 */
internal fun resolvePageTransitionType(route: String?): DawnPageTransitionType {
    val isModal = when (route?.substringBefore('?')) {
        "import", "profile_import", "course_editor" -> true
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
    sharedTimetableRequests: SharedTimetableRequests,
    session: DawnToolsSession,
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
            onAlarm = { navController.navigate("smart_alarm") },
            onManageTimetable = { navController.navigate("profile_manager") },
        )
    }
    toolDestination(DawnToolDestination.SmartAlarm) {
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
}
