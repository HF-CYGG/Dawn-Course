package com.dawncourse.feature.availability

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.dawncourse.core.domain.availability.Availability
import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.availability.AvailabilityState
import com.dawncourse.core.ui.components.DawnRollingNumberText
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnSwitchRow
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.dawnGlyphColors
import com.dawncourse.core.ui.components.rememberDawnPressIndication
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnSegmentedControl
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.rememberListInsets
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

const val AVAILABILITY_ROUTE = "availability"

/** 保持 VM 的读取、过期重算和分享边界，页面只投影现有状态。 */
@Composable
fun AvailabilityRoute(
    source: AvailabilitySource,
    incoming: List<AvailabilityMember>,
    onAddMember: () -> Unit,
    onShare: (AvailabilityProfile) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AvailabilityViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    var focusedPeerId by rememberSaveable { mutableStateOf<String?>(null) }
    var allDay by rememberSaveable { mutableStateOf(false) }
    var weekIndex by remember(source) { mutableStateOf(0) }
    var chosenStart by remember(source) { mutableStateOf<Instant?>(null) }
    var observedExpiry by remember { mutableStateOf(Instant.MIN) }
    LaunchedEffect(source) { viewModel.load(source) }
    LaunchedEffect(incoming) { viewModel.setMembers(incoming) }
    LaunchedEffect(state.nextExpiry, state.evaluatedAt) {
        val next = state.nextExpiry ?: return@LaunchedEffect
        awaitAvailabilityExpiry(next)
        observedExpiry = next
        viewModel.recompute()
    }

    val local = state.local
    val focusedPeer = state.members.firstOrNull { it.id == focusedPeerId }
    val profiles = remember(local, state.members) { listOfNotNull(local) + state.members.map { it.profile } }
    val evaluatedAt = remember(state.evaluatedAt, profiles, observedExpiry) {
        maxOf(state.evaluatedAt, observedExpiry, Instant.now())
    }
    val hours = remember(state.cells, state.zone) {
        availabilityHours(state.cells.map { it.interval }, state.zone)
    }
    val dates = remember(hours, local, state.zone) {
        if (hours.isEmpty() || local == null) {
            emptyList()
        } else {
            val first = local.coverage.start.atZone(state.zone).toLocalDate()
            val last = local.coverage.end.minusNanos(1).atZone(state.zone).toLocalDate()
            generateSequence(first) { day -> day.plusDays(1).takeIf { it <= last } }.toList().chunked(7)
        }
    }
    val page = weekIndex.coerceIn(0, dates.lastIndex.coerceAtLeast(0))
    val shownDates = dates.getOrNull(page).orEmpty()
    val shownHours = remember(hours, shownDates, allDay) {
        hours.filter { it.date in shownDates && (allDay || it.hour in 8..21) }
            .groupBy { it.date }.mapValues { (_, day) -> day.groupBy { it.hour } }
    }
    val summaries = remember(shownHours, profiles, evaluatedAt) {
        shownHours.values.flatMap { it.values.flatten() }.associateWith { it.summarize(profiles, evaluatedAt) }
    }
    val recommendations = remember(state.commonFree, profiles, evaluatedAt) {
        // VM 异步重算期间，旧推荐仍须满足此刻的全部成员状态。
        state.commonFree.filter { span -> profiles.all { it.state(span, evaluatedAt) == AvailabilityState.FREE } }
    }
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(state.zone, locale) {
        AvailabilityFormat(
            state.zone, locale,
            datePattern = DateFormat.getBestDateTimePattern(locale, "EEE MMM d"),
        )
    }

    val reducedMotion = LocalReducedMotion.current
    val listInset = rememberListInsets()
    val sectionInset = Modifier.padding(horizontal = listInset)
    Box(modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            state.failure?.let { failure ->
                item {
                    val readFailed = failure == AvailabilityFailure.SOURCE
                    DawnInlineBanner(
                        tone = if (readFailed) DawnHealthTone.BLOCKED else DawnHealthTone.ATTENTION,
                        title = stringResource(if (readFailed) R.string.availability_read_error else R.string.availability_limit_error),
                        actionLabel = if (readFailed) stringResource(R.string.availability_reload) else null,
                        onAction = if (readFailed) ({ viewModel.load(source) }) else null,
                        modifier = sectionInset,
                    )
                }
            }
            item("members") {
                AvailabilityMembers(
                    members = state.members,
                    focusedPeerId = focusedPeer?.id,
                    canShare = local != null && evaluatedAt < local.expiresAt,
                    onFocus = { focusedPeerId = it },
                    onAdd = onAddMember,
                    onShare = {
                        // 使用点击时仍有效的本地快照，沿用既有分享确认流程。
                        viewModel.state.value.local?.takeIf { Instant.now() < it.expiresAt }?.let(onShare)
                    },
                    modifier = sectionInset.then(if (reducedMotion) Modifier else Modifier.animateItem()),
                )
            }
            if (local != null && state.members.isNotEmpty()) {
                item("recommendations") {
                    AvailabilityRecommendations(
                        recommendations,
                        format,
                        sectionInset.then(if (reducedMotion) Modifier else Modifier.animateItem()),
                    )
                }
            }
            if (shownDates.isNotEmpty()) {
                item("heatmap") {
                    AvailabilityHeatmap(
                        dates = shownDates,
                        hours = shownHours,
                        summaries = summaries,
                        ownBlocked = state.ownBlocked,
                        format = format,
                        total = profiles.size,
                        allDay = allDay,
                        onAllDay = { allDay = it },
                        previousPage = if (page > 0) ({ weekIndex = page - 1 }) else null,
                        nextPage = if (page < dates.lastIndex) ({ weekIndex = page + 1 }) else null,
                        focusedStart = chosenStart,
                        controlsInset = listInset,
                        onOpenHour = { chosenStart = it.interval.start },
                    )
                }
            }
        }
        // 加载条叠在列表顶边淡入淡出，避免加载完成后移除条目引起卡片跳动。
        AnimatedVisibility(
            visible = state.loading,
            enter = fadeIn(DawnMotionTokens.quickFloatTween(reducedMotion)),
            exit = fadeOut(DawnMotionTokens.quickFloatTween(reducedMotion)),
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = listInset),
        ) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }

    val chosenHour = hours.firstOrNull { it.interval.start == chosenStart }
    LaunchedEffect(chosenStart, chosenHour, local) {
        if (chosenStart != null && (chosenHour == null || local == null)) chosenStart = null
    }
    if (local != null && chosenHour != null) {
        val peers = focusedPeer?.let { listOf(it) + state.members.filter { member -> member.id != it.id } }
            ?: state.members
        AvailabilityHourDetails(
            hour = chosenHour,
            repeated = hours.count { it.date == chosenHour.date && it.hour == chosenHour.hour } > 1,
            format = format,
            local = local,
            peers = peers,
            ownBlocked = state.ownBlocked,
            evaluatedAt = evaluatedAt,
            onDismiss = { chosenStart = null },
            onWholeHour = { block ->
                val current = viewModel.state.value
                current.local?.let { snapshot ->
                    chosenHour.blockChanges(snapshot.coverage, current.ownBlocked, block)
                        .forEach(viewModel::toggleUnavailable)
                }
            },
            onSlice = { slot, block ->
                val current = viewModel.state.value
                if ((slot in current.ownBlocked) != block) viewModel.toggleUnavailable(slot)
            },
        )
    }
}

/** 全员都计入比对，点选成员可在详情中优先查看。 */
@Composable
private fun AvailabilityMembers(
    members: List<AvailabilityMember>,
    focusedPeerId: String?,
    canShare: Boolean,
    onFocus: (String?) -> Unit,
    onAdd: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    DawnGroupCard(contentPadding = PaddingValues(16.dp), modifier = modifier) {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.availability_workspace),
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
            )
            val colors = dawnGlyphColors(DawnGlyphTone.Teal)
            val resources = LocalContext.current.resources
            Surface(shape = CircleShape, color = colors.containerColor) {
                DawnRollingNumberText(
                    value = members.size + 1,
                    format = { count -> resources.getString(R.string.availability_members, count) },
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.contentColor,
                )
            }
        }
        val reducedMotion = LocalReducedMotion.current
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                AvailabilityMemberPill(stringResource(R.string.availability_me), focusedPeerId == null) { onFocus(null) }
            }
            items(members, key = { it.id }) { peer ->
                AvailabilityMemberPill(
                    name = peer.name,
                    isSelected = focusedPeerId == peer.id,
                    modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                ) { onFocus(peer.id) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onAdd,
                enabled = members.size + 1 < Availability.MAX_MEMBERS,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.availability_receive_snapshot), textAlign = TextAlign.Center)
            }
            FilledTonalButton(
                onClick = onShare,
                enabled = canShare,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.availability_share_snapshot), textAlign = TextAlign.Center)
            }
        }
        if (members.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(surfaces.block.copy(alpha = 0.6f)).padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.availability_member_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
      }
    }
}

/** 可见胶囊保持紧凑，独立的外层提供完整触控区域。 */
@Composable
private fun AvailabilityMemberPill(
    name: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    val reducedMotion = LocalReducedMotion.current
    val fill by animateColorAsState(
        if (isSelected) scheme.primaryContainer else surfaces.block,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion), label = "memberFill",
    )
    val interaction = remember { MutableInteractionSource() }
    Box(modifier.heightIn(min = 48.dp).semantics { selected = isSelected }
        .pressScale(interaction, pressedScale = 0.95f)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(Modifier.height(34.dp).clip(CircleShape).background(fill)
            .then(if (isSelected) Modifier.border(1.dp, scheme.primary, CircleShape) else Modifier)
            .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).background(scheme.primary, CircleShape))
            Text(name, Modifier.widthIn(max = 160.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** 顺序沿用 VM 返回结果，展开才显示其余建议。 */
@Composable
private fun AvailabilityRecommendations(
    spans: List<AvailabilityInterval>,
    format: AvailabilityFormat,
    modifier: Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    DawnGroupCard(
        title = stringResource(R.string.availability_together),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = modifier,
    ) {
        if (spans.isEmpty()) {
            Text(
                stringResource(R.string.availability_no_overlap),
                Modifier.padding(vertical = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        spans.take(4).forEach { RecommendationRow(it, format) }
        if (spans.size > 4) {
            DawnUnfold(expanded = expanded) {
                Column { spans.drop(4).forEach { RecommendationRow(it, format) } }
            }
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp),
            ) {
                Text(stringResource(if (expanded) R.string.availability_show_less else R.string.availability_show_more))
            }
        }
    }
}

@Composable
private fun RecommendationRow(span: AvailabilityInterval, format: AvailabilityFormat) {
    val minutes = Duration.between(span.start, span.end).toMinutes()
    val duration = when {
        minutes == 0L -> stringResource(R.string.availability_less_than_minute)
        minutes < 60 -> stringResource(R.string.availability_minutes, minutes)
        minutes % 60 == 0L -> stringResource(R.string.availability_hours, minutes / 60)
        else -> stringResource(R.string.availability_hours_minutes, minutes / 60, minutes % 60)
    }
    val surfaces = rememberDawnSettingsSurfacePalette()
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Rounded.AutoAwesome, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            format.span(span, includeDate = true),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
        )
        Text(duration, color = surfaces.onSurface, style = MaterialTheme.typography.labelMedium.tabularNumbers())
    }
}

/** 热图和图例复用四个筛选分类，单人和多人各自提供标签与颜色。 */
private enum class HeatCategory(@StringRes val soloLabel: Int, @StringRes val groupLabel: Int) {
    FREE(R.string.availability_free, R.string.availability_all_free),
    BUSY(R.string.availability_course_busy, R.string.availability_some_free),
    UNAVAILABLE(R.string.availability_personally_blocked, R.string.availability_none_free),
    UNKNOWN(R.string.availability_unknown, R.string.availability_unknown),
}

/** 日期列和实际点击盒使用同一宽度下限。 */
private val HeatTileTouchSize = 48.dp

/** 窄屏和大字横向滚动整个网格，所有格子保留独立触控区域。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AvailabilityHeatmap(
    dates: List<LocalDate>,
    hours: Map<LocalDate, Map<Int, List<AvailabilityHour>>>,
    summaries: Map<AvailabilityHour, AvailabilityHourSummary>,
    ownBlocked: Set<AvailabilityInterval>,
    format: AvailabilityFormat,
    total: Int,
    allDay: Boolean,
    onAllDay: (Boolean) -> Unit,
    previousPage: (() -> Unit)?,
    nextPage: (() -> Unit)?,
    focusedStart: Instant?,
    controlsInset: Dp,
    onOpenHour: (AvailabilityHour) -> Unit,
) {
    val daytime = stringResource(R.string.availability_daytime)
    val fullDay = stringResource(R.string.availability_full_day)
    val surfaces = rememberDawnSettingsSurfacePalette()
    val scheme = MaterialTheme.colorScheme
    val amber = dawnGlyphColors(DawnGlyphTone.Amber)
    val dark = scheme.background.luminance() < 0.5f
    val solo = total == 1
    val quietFill = if (dark) Color(0xFF131416) else surfaces.block.copy(alpha = 0.55f)
    val allFreeFill = if (dark) Color(0xFF1A5E4B) else Color(0xFFC5EFE0)
    val someFreeFill = if (dark) Color(0xFF173D35) else Color(0xFFE0F5ED)
    val fills = mapOf(
        HeatCategory.FREE to if (solo) quietFill else allFreeFill,
        HeatCategory.BUSY to if (solo) scheme.primaryContainer else someFreeFill,
        HeatCategory.UNAVAILABLE to if (solo) amber.containerColor else quietFill,
        HeatCategory.UNKNOWN to surfaces.block,
    )
    val unknownHatch = scheme.onSurfaceVariant.copy(alpha = 0.45f)
    val reducedMotion = LocalReducedMotion.current
    val today = LocalDate.now(format.zoneId)
    val todayLabel = stringResource(R.string.availability_today)
    val labelStyle = MaterialTheme.typography.labelSmall.tabularNumbers()
    var highlighted by remember(total) { mutableStateOf<HeatCategory?>(null) }

    // 底部圆角留在网格之外，边上的触控盒保留完整矩形。
    DawnGroupCard(
        title = stringResource(R.string.availability_heatmap),
        contentPadding = PaddingValues(top = 8.dp, bottom = DawnDesignTokens.RadiusListGroup),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = controlsInset)) {
            DawnSegmentedControl(
                options = listOf(daytime, fullDay),
                selectedIndex = if (allDay) 1 else 0,
                labelOf = { it },
                onSelect = { index, _ -> onAllDay(index == 1) },
                modifier = Modifier,
            )
            FlowRow(
                Modifier.padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                HeatCategory.entries.forEach { category ->
                    HeatLegend(
                        label = if (solo) category.soloLabel else category.groupLabel,
                        fill = fills.getValue(category),
                        secondaryFill = surfaces.block.takeIf { !solo && category == HeatCategory.BUSY },
                        selected = highlighted == category,
                        hatch = unknownHatch.takeIf { category == HeatCategory.UNKNOWN },
                    ) {
                        highlighted = if (highlighted == category) null else category
                    }
                }
            }
            if (previousPage != null || nextPage != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { previousPage?.invoke() }, enabled = previousPage != null) {
                        Text(stringResource(R.string.availability_previous_days))
                    }
                    TextButton(onClick = { nextPage?.invoke() }, enabled = nextPage != null) {
                        Text(stringResource(R.string.availability_next_days))
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val largeText = density.fontScale >= 1.3f
            val scale = if (largeText) density.fontScale else 1f
            val idealAxis = 24.dp * scale
            val minimumTile = HeatTileTouchSize * scale
            val viewport = constraints.maxWidth
            val (axisWidth, gridPixels) = with(density) {
                val tiles = minimumTile.roundToPx() * dates.size
                val idealAxisPixels = idealAxis.roundToPx()
                // 在恰好够宽的窗口把像素舍入差留给轴，保证七格都达到点击盒下限。
                val axisPixels = if (viewport >= (idealAxis + minimumTile * dates.size).roundToPx()) {
                    minOf(idealAxisPixels, viewport - tiles)
                } else {
                    idealAxisPixels
                }
                axisPixels.toDp() to maxOf(viewport, axisPixels + tiles)
            }
            val overflow = gridPixels > viewport
            val scrollable = largeText || overflow
            val scroll = rememberScrollState()
            Column(
                Modifier.then(if (scrollable) Modifier.horizontalScroll(scroll) else Modifier)
                    .width(with(density) { gridPixels.toDp() })
                    .animateContentSize(DawnMotionTokens.cardSizeSpec(reducedMotion)),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width(axisWidth))
                    dates.forEach { date ->
                        val isToday = date == today
                        Column(
                            Modifier.weight(1f).semantics {
                                heading()
                                if (isToday) contentDescription = todayLabel
                            },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                format.weekdayShort(date), maxLines = 1, textAlign = TextAlign.Center,
                                overflow = TextOverflow.Ellipsis,
                                color = if (isToday) scheme.primary else scheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Box(
                                Modifier.sizeIn(minWidth = 22.dp, minHeight = 22.dp)
                                    .then(if (isToday) Modifier.background(scheme.primary, CircleShape) else Modifier)
                                    .padding(horizontal = 3.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    format.dayNumber(date), maxLines = 1,
                                    color = if (isToday) scheme.onPrimary else scheme.onSurfaceVariant,
                                    style = labelStyle,
                                )
                            }
                        }
                    }
                }
                val timeRange = if (allDay) 0..23 else 8..21
                timeRange.forEach { hour ->
                    val occurrences = dates.map { day -> hours[day]?.get(hour).orEmpty() }
                    repeat(occurrences.maxOf { it.size }.coerceAtLeast(1)) { index ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (index == 0) format.hour(hour) else stringResource(R.string.availability_repeated_hour_axis, hour, index + 1),
                                Modifier.width(axisWidth).padding(end = 2.dp),
                                color = scheme.onSurfaceVariant,
                                style = labelStyle,
                                textAlign = TextAlign.End,
                                maxLines = 2,
                            )
                            occurrences.forEach { day ->
                                val entry = day.getOrNull(index)
                                val summary = entry?.let { summaries[it] }
                                if (entry == null || summary == null) {
                                    Box(Modifier.weight(1f).height(HeatTileTouchSize), contentAlignment = Alignment.Center) {
                                        Text("–", Modifier.clearAndSetSemantics { }, color = scheme.onSurfaceVariant)
                                    }
                                } else {
                                    HeatTile(
                                        hour = entry,
                                        summary = summary,
                                        format = format,
                                        total = total,
                                        repeated = day.size > 1,
                                        blocked = entry.slices.any { it.slot in ownBlocked },
                                        modifier = Modifier.weight(1f),
                                        focused = entry.interval.start == focusedStart,
                                        highlighted = highlighted,
                                        fills = fills,
                                        unknownHatch = unknownHatch,
                                        onClick = { onOpenHour(entry) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (overflow && scroll.value < scroll.maxValue) {
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                val colors = if (rtl) listOf(surfaces.card, Color.Transparent) else listOf(Color.Transparent, surfaces.card)
                Box(Modifier.matchParentSize()) {
                    Box(
                        Modifier.align(Alignment.CenterEnd).width(18.dp).fillMaxHeight()
                            .background(Brush.horizontalGradient(colors)),
                    )
                }
            }
        }
    }
}

/** 图例色块直接使用数据格的填色与斜纹。 */
@Composable
private fun HeatLegend(@StringRes label: Int, fill: Color, secondaryFill: Color?, selected: Boolean, hatch: Color?, onClick: () -> Unit) {
    Row(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { this.selected = selected }
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(fill)) {
            if (hatch != null) Hatching(Modifier.fillMaxSize(), hatch)
        }
        if (secondaryFill != null) {
            Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(secondaryFill))
        }
        Text(
            stringResource(label), style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/** 有未知切片时使用中性斜纹；数字只表示逐人确认的全程空闲人数。 */
@Composable
private fun HeatTile(
    hour: AvailabilityHour,
    summary: AvailabilityHourSummary,
    format: AvailabilityFormat,
    total: Int,
    repeated: Boolean,
    blocked: Boolean,
    modifier: Modifier = Modifier,
    focused: Boolean,
    highlighted: HeatCategory?,
    fills: Map<HeatCategory, Color>,
    unknownHatch: Color,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    val amber = dawnGlyphColors(DawnGlyphTone.Amber)
    val allFree = total > 1 && summary.free == total
    val dark = scheme.background.luminance() < 0.5f
    val category = when {
        summary.hasUnknown -> HeatCategory.UNKNOWN
        total == 1 && blocked -> HeatCategory.UNAVAILABLE
        total == 1 && summary.hasBusy -> HeatCategory.BUSY
        total == 1 || allFree -> HeatCategory.FREE
        summary.free > 0 -> HeatCategory.BUSY
        else -> HeatCategory.UNAVAILABLE
    }
    val targetFill = if (total > 1 && category == HeatCategory.BUSY && summary.free < total - summary.free) {
        surfaces.block
    } else {
        fills.getValue(category)
    }
    val reducedMotion = LocalReducedMotion.current
    val fill by animateColorAsState(targetFill, DawnMotionTokens.quickColorTween(reducedMotion), label = "heatFill")
    val focusBorder by animateColorAsState(
        if (focused) scheme.primary else Color.Transparent,
        DawnMotionTokens.quickColorTween(reducedMotion), label = "heatFocus",
    )
    val dim by animateFloatAsState(if (highlighted == null || highlighted == category) 1f else 0.25f,
        DawnMotionTokens.quickFloatTween(reducedMotion), label = "heatDim")
    val status = when {
        !hour.complete -> stringResource(R.string.availability_partial_hour)
        total > 1 -> stringResource(R.string.availability_confirmed_free, summary.free, total)
        summary.hasUnknown -> stringResource(R.string.availability_unknown)
        blocked -> stringResource(R.string.availability_personally_blocked)
        summary.hasBusy -> stringResource(R.string.availability_course_busy)
        else -> stringResource(R.string.availability_free)
    }
    val reportedStatus = when {
        summary.hasUnknown && (total > 1 || !hour.complete) ->
            stringResource(R.string.availability_with_unknown, status)
        total == 1 && blocked && summary.hasUnknown ->
            stringResource(R.string.availability_with_blocked, status)
        else -> status
    }
    val accessibleLabel = stringResource(
        R.string.availability_hour_description,
        format.span(hour.interval, includeDate = true, showOffsets = repeated),
        reportedStatus,
    )
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    Box(
        modifier.heightIn(min = HeatTileTouchSize).clip(RoundedCornerShape(8.dp))
            .semantics { contentDescription = accessibleLabel }
            .clickable(
                interactionSource = interaction,
                indication = rememberDawnPressIndication(),
                role = Role.Button,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            // 相邻格子各留 2dp 绘制间距，按压使用标准 Ink 反馈替代缩放。
            Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 7.dp).heightIn(min = 34.dp)
                .alpha(dim).clip(RoundedCornerShape(8.dp)).background(fill)
                .border(1.5.dp, focusBorder, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (summary.hasUnknown) Hatching(Modifier.matchParentSize(), unknownHatch)
            if (total == 1 && blocked) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(2.dp).size(8.dp)
                        .clip(RoundedCornerShape(2.dp)).background(amber.containerColor),
                ) {
                    Hatching(Modifier.fillMaxSize(), amber.contentColor)
                }
            }
            if (total > 1) {
                val label = if (hour.complete) stringResource(R.string.availability_ratio, summary.free, total) else "–"
                Text(
                    label,
                    Modifier.clearAndSetSemantics { }.background(if (summary.hasUnknown) surfaces.block else Color.Transparent),
                    color = if (allFree && !summary.hasUnknown) { if (dark) Color(0xFFB4F3DB) else Color(0xFF135247) } else surfaces.onSurface,
                    style = MaterialTheme.typography.labelSmall.tabularNumbers().copy(fontSize = 10.sp),
                )
            }
        }
    }
}

/** 按 45° 绘制连续斜纹，显式裁切到控件边界。 */
@Composable
private fun Hatching(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        clipRect {
            val spacing = 6.dp.toPx()
            var start = -size.height + spacing / 2
            while (start < size.width) {
                drawLine(color, Offset(start, size.height), Offset(start + size.height, 0f), 1.dp.toPx())
                start += spacing
            }
        }
    }
}

/** 详情保留原切片，批量开关只传递明确的目标状态。 */
@Composable
private fun AvailabilityHourDetails(
    hour: AvailabilityHour,
    repeated: Boolean,
    format: AvailabilityFormat,
    local: AvailabilityProfile,
    peers: List<AvailabilityMember>,
    ownBlocked: Set<AvailabilityInterval>,
    evaluatedAt: Instant,
    onDismiss: () -> Unit,
    onWholeHour: (Boolean) -> Unit,
    onSlice: (AvailabilityInterval, Boolean) -> Unit,
) {
    val me = stringResource(R.string.availability_me)
    val participants = remember(me, peers, local) { listOf(me to local) + peers.map { it.name to it.profile } }
    val summary = remember(hour, participants, evaluatedAt) { hour.summarize(participants.map { it.second }, evaluatedAt) }
    val detail = if (hour.complete) {
        stringResource(R.string.availability_confirmed_free, summary.free, participants.size)
    } else {
        stringResource(R.string.availability_partial_hour)
    }
    val subtitle = if (summary.hasUnknown && hour.complete) {
        stringResource(R.string.availability_with_unknown, detail)
    } else {
        detail
    }
    val fullyBlocked = hour.slices.all { it.slot in ownBlocked }
    val reducedMotion = LocalReducedMotion.current
    DawnFormSheet(
        title = format.span(hour.interval, includeDate = true, showOffsets = repeated),
        subtitle = subtitle,
        onDismissRequest = onDismiss,
        scrollContent = false,
    ) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hour.canToggleWhole(local.coverage)) {
                item {
                    FilledTonalButton(
                        onClick = { onWholeHour(!fullyBlocked) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(if (fullyBlocked) R.string.availability_unblock_hour else R.string.availability_block_hour))
                    }
                }
            }
            items(hour.slices, key = { it.slot.start.toString() }) { slice ->
                AvailabilitySliceDetails(
                    slice = slice,
                    format = format,
                    repeated = repeated,
                    participants = participants,
                    blocked = slice.slot in ownBlocked,
                    canToggle = slice.slot.intersection(local.coverage) == slice.slot,
                    evaluatedAt = evaluatedAt,
                    modifier = if (reducedMotion) Modifier else Modifier.animateItem(),
                    onToggle = { onSlice(slice.slot, it) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AvailabilitySliceDetails(
    slice: AvailabilityHourSlice,
    format: AvailabilityFormat,
    repeated: Boolean,
    participants: List<Pair<String, AvailabilityProfile>>,
    blocked: Boolean,
    canToggle: Boolean,
    evaluatedAt: Instant,
    modifier: Modifier = Modifier,
    onToggle: (Boolean) -> Unit,
) {
    val statuses = remember(participants, slice.visible, evaluatedAt) {
        participants.map { (name, profile) -> name to profile.state(slice.visible, evaluatedAt) }
    }
    val surfaces = rememberDawnSettingsSurfacePalette()
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                format.span(slice.visible, showOffsets = repeated),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall.tabularNumbers(),
                fontWeight = FontWeight.SemiBold,
            )
            SliceHeatCell(statuses.map { it.second })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                statuses.take(2).forEachIndexed { index, (name, state) ->
                    MemberStatus(name, state, personallyBlocked = index == 0 && blocked)
                }
            }
            if (statuses.size > 2) {
                DawnUnfold(expanded = expanded) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        statuses.drop(2).forEach { (name, state) -> MemberStatus(name, state) }
                    }
                }
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(
                        if (expanded) stringResource(R.string.availability_show_less) else
                            stringResource(R.string.availability_other_members, statuses.size - 2),
                        style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                    )
                }
            }
            if (canToggle) {
                HorizontalDivider(color = surfaces.divider, thickness = DawnDesignTokens.ListHairline)
                DawnSwitchRow(
                    title = stringResource(R.string.availability_personally_blocked),
                    checked = blocked,
                    onCheckedChange = onToggle,
                    subtitle = if (slice.visible != slice.slot) {
                        format.span(slice.slot, includeDate = true, showOffsets = repeated)
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun MemberStatus(name: String, state: AvailabilityState, personallyBlocked: Boolean = false) {
    val tone = when {
        personallyBlocked -> DawnGlyphTone.Amber
        state == AvailabilityState.FREE -> DawnGlyphTone.Teal
        state == AvailabilityState.BUSY -> DawnGlyphTone.Danger
        else -> DawnGlyphTone.Neutral
    }
    val label = when {
        personallyBlocked -> R.string.availability_personally_blocked
        state == AvailabilityState.FREE -> R.string.availability_free
        state == AvailabilityState.BUSY -> R.string.availability_busy
        else -> R.string.availability_unknown
    }
    val colors = dawnGlyphColors(tone)
    val text = stringResource(R.string.availability_member_status, name, stringResource(label))
    if (state == AvailabilityState.UNKNOWN) {
        Box(Modifier.clip(RoundedCornerShape(20.dp)).background(colors.containerColor)) {
            Hatching(Modifier.matchParentSize(), colors.contentColor.copy(alpha = 0.27f))
            Text(
                text,
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                color = colors.contentColor,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    } else {
        DawnStatusPill(text, colors.containerColor, colors.contentColor)
    }
}

/** 空闲、忙碌、未知三段，未知保持中性色斜纹。 */
@Composable
private fun SliceHeatCell(states: List<AvailabilityState>) {
    val counts = states.groupingBy { it }.eachCount()
    val free = counts[AvailabilityState.FREE] ?: 0
    val busy = counts[AvailabilityState.BUSY] ?: 0
    val unknown = counts[AvailabilityState.UNKNOWN] ?: 0
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))) {
        if (free > 0) Box(Modifier.weight(free.toFloat()).height(8.dp).background(scheme.primary))
        if (busy > 0) Box(Modifier.weight(busy.toFloat()).height(8.dp).background(scheme.error))
        if (unknown > 0) {
            Hatching(Modifier.weight(unknown.toFloat()).height(8.dp).background(surfaces.inset), surfaces.onSurface)
        }
    }
    Text(
        stringResource(R.string.availability_counts, free, busy, unknown),
        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
    )
}
