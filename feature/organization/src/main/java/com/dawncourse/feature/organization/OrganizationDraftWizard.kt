package com.dawncourse.feature.organization

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.organization.OrganizationId
import com.dawncourse.core.domain.organization.OrganizationRoster
import com.dawncourse.core.domain.organization.OrganizationSchedule
import com.dawncourse.core.domain.organization.OrganizationScheduleLimits
import com.dawncourse.core.domain.organization.OrganizationSlot
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnHealthTone
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnStepperBar
import com.dawncourse.core.ui.components.DawnStepperControl
import com.dawncourse.core.ui.components.WheelTimePicker
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

private val draftTime = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT)

/** 保留已有字符串格式，所有时区约束仍由 toSlot 判定。 */
internal data class SlotDraft(
    val id: OrganizationId,
    val starts: String,
    val ends: String,
    val count: Int = 1,
    val department: OrganizationId? = null,
    val tags: Set<OrganizationId> = emptySet(),
) {
    fun toSlot(zone: ZoneId): OrganizationSlot? = runCatching {
        fun instant(text: String): Instant {
            val local = LocalDateTime.parse(text, draftTime)
            require(zone.rules.getValidOffsets(local).size == 1)
            return local.atZone(zone).toInstant()
        }
        val period = AvailabilityInterval(instant(starts), instant(ends))
        require(period.start > Instant.now() && Duration.between(period.start, period.end) <= Duration.ofDays(1))
        OrganizationSlot(id, period, department, tags, count)
    }.getOrNull()
}

/** 默认班次保留原有的当地明天上午时段。 */
private fun blankSlot(zone: ZoneId): SlotDraft {
    val morning = LocalDate.now(zone).plusDays(1).atTime(9, 0)
    return SlotDraft(OrganizationId.create(), draftTime.format(morning), draftTime.format(morning.plusHours(1)))
}

/** 编辑已有班次时转回当前设备时区的原格式。 */
private fun OrganizationSlot.draft(zone: ZoneId) =
    SlotDraft(id, draftTime.withZone(zone).format(interval.start), draftTime.withZone(zone).format(interval.end),
        requiredCount, departmentId, requiredTagIds)

/** 暂存班次编辑字段，UUID 和日期字符串使用系统可保存的类型。 */
internal val organizationSlotDraftsSaver = listSaver<List<SlotDraft>, ArrayList<String>>(
    save = { slots ->
        slots.map { slot ->
            arrayListOf(slot.id.value, slot.starts, slot.ends, slot.count.toString(), slot.department?.value.orEmpty())
                .apply { addAll(slot.tags.map { it.value }) }
        }
    },
    restore = { slots ->
        slots.map { fields ->
            SlotDraft(
                id = OrganizationId(fields[0]),
                starts = fields[1],
                ends = fields[2],
                count = fields[3].toInt(),
                department = fields[4].takeIf(String::isNotEmpty)?.let(::OrganizationId),
                tags = fields.drop(5).map(::OrganizationId).toSet(),
            )
        }
    },
)

/** 路由持有向导的编辑状态，列表回收只释放界面与临时选择器。 */
internal class OrganizationDraftEditor(
    val name: MutableState<String>,
    val slots: MutableState<List<SlotDraft>>,
    val active: MutableState<Int>,
    val review: MutableState<Boolean>,
    val maximumWork: MutableState<String>,
    val minimumGap: MutableState<String>,
)

/** 在路由的组织、排班和编辑会话作用域中保存非凭据字段。 */
@Composable
internal fun rememberOrganizationDraftEditor(schedule: OrganizationSchedule?, zone: ZoneId): OrganizationDraftEditor {
    val limits = schedule?.constraints ?: OrganizationScheduleLimits()
    return OrganizationDraftEditor(
        name = rememberSaveable { mutableStateOf(schedule?.name.orEmpty()) },
        slots = key(zone.id) {
            rememberSaveable(stateSaver = organizationSlotDraftsSaver) {
                mutableStateOf(schedule?.slots.orEmpty().map { it.draft(zone) }.ifEmpty { listOf(blankSlot(zone)) })
            }
        },
        active = rememberSaveable { mutableStateOf(0) },
        review = rememberSaveable { mutableStateOf(false) },
        maximumWork = rememberSaveable { mutableStateOf(limits.maxWorkMinutesPerMember?.toString().orEmpty()) },
        minimumGap = rememberSaveable { mutableStateOf(limits.minGapMinutes?.toString().orEmpty()) },
    )
}

/** 草稿独立于求解、审阅和发布。 */
@Composable
internal fun OrganizationDraftWizard(
    schedule: OrganizationSchedule?,
    roster: OrganizationRoster?,
    zone: ZoneId,
    enabled: Boolean,
    editor: OrganizationDraftEditor,
    onSave: (String, List<OrganizationSlot>, OrganizationScheduleLimits?) -> Unit,
    onCancel: () -> Unit,
) {
    var name by editor.name
    var slots by editor.slots
    var active by editor.active
    var review by editor.review
    var maximumWork by editor.maximumWork
    var minimumGap by editor.minimumGap
    var picker by remember(editor.slots) { mutableStateOf<SlotTimeRequest?>(null) }
    val originalLimits = schedule?.constraints ?: OrganizationScheduleLimits()
    val work = maximumWork.toIntOrNull()?.takeIf { it in 1..133_920 }
    val gap = minimumGap.toIntOrNull()?.takeIf { it in 0..1_440 }
    val limitsValid = (maximumWork.isEmpty() || work != null) && (minimumGap.isEmpty() || gap != null)
    val index = active.coerceIn(slots.indices)
    val draft = slots[index]
    val ready = slots.mapNotNull { it.toSlot(zone) }
    val reducedMotion = LocalReducedMotion.current
    fun change(next: SlotDraft) { slots = slots.toMutableList().also { it[index] = next } }

    DawnGroupCard(
        title = stringResource(if (schedule == null) R.string.org_new_draft else R.string.org_edit_draft),
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DawnStepperBar(
                listOf(stringResource(R.string.org_step_slots), stringResource(R.string.org_step_preview)),
                activeIndex = if (review) 1 else 0,
            )
            AnimatedContent(
                targetState = review,
                transitionSpec = {
                    DawnMotionTokens.cardStepTransform(
                        forward = targetState,
                        reducedMotion = reducedMotion,
                    )
                },
                label = "organizationDraftWizardStep",
            ) { isReview ->
                val stepActive = isReview == review
                val stepEnabled = enabled && stepActive
                val stepModifier = if (stepActive) Modifier
                    else Modifier.clearAndSetSemantics { hideFromAccessibility() }
                Column(stepModifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!isReview) {
                        OutlinedTextField(
                            name, { if (it.length <= 80) name = it }, label = { Text(stringResource(R.string.org_name)) },
                            singleLine = true, enabled = stepEnabled, modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(maximumWork, { input ->
                            if (input.length <= 6 && input.all(Char::isDigit)) maximumWork = input
                        }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                            label = { Text(stringResource(R.string.org_max_work_minutes)) }, isError = maximumWork.isNotEmpty() && work == null,
                            textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                            enabled = stepEnabled, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(minimumGap, { input ->
                            if (input.length <= 4 && input.all(Char::isDigit)) minimumGap = input
                        }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                            label = { Text(stringResource(R.string.org_min_gap_minutes)) }, isError = minimumGap.isNotEmpty() && gap == null,
                            textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                            enabled = stepEnabled, modifier = Modifier.fillMaxWidth())
                        OrganizationDetail(stringResource(R.string.org_limits_help))
                        val slotList = rememberLazyListState()
                        LaunchedEffect(index) {
                            if (slotList.layoutInfo.visibleItemsInfo.none { it.index == index }) slotList.scrollToItem(index)
                        }
                        LazyRow(state = slotList, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            itemsIndexed(slots, key = { _, slot -> slot.id.value }) { at, _ ->
                                FilterChip(
                                    selected = at == index, onClick = { active = at }, enabled = stepEnabled,
                                    label = { OrganizationDetail(stringResource(R.string.org_slot_number, at + 1)) },
                                )
                            }
                            item {
                                FilterChip(
                                    selected = false,
                                    onClick = { slots = slots + blankSlot(zone); active = slots.lastIndex },
                                    enabled = stepEnabled && slots.size < 80,
                                    leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                                    label = { Text(stringResource(R.string.org_add_slot)) },
                                )
                            }
                        }
                        OrganizationBlock(Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OrganizationDetail(stringResource(R.string.org_slot_index, index + 1, slots.size), Modifier.weight(1f))
                                IconButton(
                                    onClick = {
                                        slots = slots.filterIndexed { at, _ -> at != index }
                                        active = index.coerceAtMost(slots.lastIndex)
                                    },
                                    enabled = stepEnabled && slots.size > 1,
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.org_remove_slot))
                                }
                            }
                            OrganizationPairedActions(
                                first = { fieldModifier ->
                                    OrganizationPickerField(
                                        stringResource(R.string.org_slot_start), draft.starts, stepEnabled,
                                        onClick = { picker = SlotTimeRequest(draft.id, true, LocalDateTime.parse(draft.starts, draftTime)) },
                                        modifier = fieldModifier,
                                    )
                                },
                                second = { fieldModifier ->
                                    OrganizationPickerField(
                                        stringResource(R.string.org_slot_end), draft.ends, stepEnabled,
                                        onClick = { picker = SlotTimeRequest(draft.id, false, LocalDateTime.parse(draft.ends, draftTime)) },
                                        modifier = fieldModifier,
                                    )
                                },
                            )
                            OrganizationDetail(stringResource(R.string.org_slot_zone, zone.id))
                            if (draft.toSlot(zone) == null) {
                                DawnInlineBanner(DawnHealthTone.ATTENTION, stringResource(R.string.org_invalid_slot_time))
                            }
                            DawnStepperControl(
                                valueText = stringResource(R.string.org_required_people, draft.count),
                                canDecrement = draft.count > 1,
                                canIncrement = draft.count < 10,
                                onDecrement = { change(draft.copy(count = draft.count - 1)) },
                                onIncrement = { change(draft.copy(count = draft.count + 1)) },
                                enabled = stepEnabled,
                            )
                            if (roster?.departments?.isNotEmpty() == true) {
                                Text(stringResource(R.string.org_department), style = MaterialTheme.typography.titleSmall)
                                OrganizationActions {
                                    roster.departments.forEach { item ->
                                        FilterChip(
                                            selected = draft.department == item.id,
                                            onClick = { change(draft.copy(department = if (draft.department == item.id) null else item.id)) },
                                            label = { Text(item.name) }, enabled = stepEnabled,
                                        )
                                    }
                                }
                            }
                            if (roster?.tags?.isNotEmpty() == true) {
                                Text(stringResource(R.string.org_tags), style = MaterialTheme.typography.titleSmall)
                                OrganizationActions {
                                    roster.tags.forEach { item ->
                                        val selected = item.id in draft.tags
                                        FilterChip(
                                            selected, onClick = {
                                                change(draft.copy(tags = if (selected) draft.tags - item.id else draft.tags + item.id))
                                            }, label = { Text(item.name) }, enabled = stepEnabled && (selected || draft.tags.size < 16),
                                        )
                                    }
                                }
                            }
                        }
                        Button(
                            onClick = { review = true }, modifier = Modifier.fillMaxWidth(),
                            enabled = stepEnabled && limitsValid && name.isNotBlank() && ready.size == slots.size,
                        ) { Text(stringResource(R.string.org_preview_draft)) }
                    } else {
                        work?.let { OrganizationDetail(stringResource(R.string.org_maximum_preview, it)) }
                        gap?.let { OrganizationDetail(stringResource(R.string.org_minimum_preview, it)) }
                        if (work == null && gap == null) OrganizationDetail(stringResource(R.string.org_no_extra_limits))
                        ready.forEach { slot ->
                            OrganizationBlock(Modifier.fillMaxWidth()) {
                                OrganizationDetail(stringResource(R.string.org_slot_span,
                                    draftTime.withZone(zone).format(slot.interval.start), draftTime.withZone(zone).format(slot.interval.end)))
                                OrganizationDetail(stringResource(R.string.org_required_people, slot.requiredCount))
                                val department = roster?.departments?.find { it.id == slot.departmentId }
                                if (department != null) Text(department.name)
                                val tags = roster?.tags.orEmpty().filter { it.id in slot.requiredTagIds }
                                if (tags.isNotEmpty()) Text(tags.joinToString { it.name })
                            }
                        }
                        TextButton(onClick = { review = false }, enabled = stepActive) { Text(stringResource(R.string.org_edit_draft)) }
                        Button(
                            onClick = {
                                // 确认时重新检查实际时间，避免预览停留到开班以后仍能保存。
                                val valid = slots.mapNotNull { it.toSlot(zone) }
                                if (valid.size == slots.size) {
                                    val limits = OrganizationScheduleLimits(work, gap)
                                    onSave(name, valid, limits.takeUnless { it == originalLimits })
                                } else {
                                    review = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = stepEnabled && limitsValid && ready.size == slots.size,
                        ) { Text(stringResource(R.string.org_save_draft)) }
                    }
                }
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.org_cancel)) }
        }
    }
    picker?.let { request ->
        OrganizationSlotTimePicker(
            request = request,
            enabled = enabled,
            onDismiss = { picker = null },
            onConfirm = { chosen ->
                val formatted = draftTime.format(chosen)
                slots = slots.map { slot ->
                    when {
                        slot.id != request.id -> slot
                        request.start -> slot.copy(starts = formatted)
                        else -> slot.copy(ends = formatted)
                    }
                }
                picker = null
            },
        )
    }
}

/** 对话框持有班次身份，日期与时间均确认后才修改对应草稿。 */
private data class SlotTimeRequest(val id: OrganizationId, val start: Boolean, val initial: LocalDateTime)

/** 先选当地日期，再用滚轮选时分。DST 校验仍走严格的 SlotDraft.toSlot。 */
@Composable
private fun OrganizationSlotTimePicker(
    request: SlotTimeRequest,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (LocalDateTime) -> Unit,
) {
    val title = stringResource(if (request.start) R.string.org_slot_start else R.string.org_slot_end)
    var date by remember(request) { mutableStateOf<LocalDate?>(null) }
    val selectedDate = date
    if (selectedDate == null) {
        OrganizationDateDialog(title, request.initial.toLocalDate(), onDismiss, onSelected = { date = it })
    } else {
        var time by remember(request) { mutableStateOf(request.initial.toLocalTime()) }
        DawnFormSheet(
            title = title, onDismissRequest = onDismiss, subtitle = selectedDate.toString(),
            actions = { actionsEnabled ->
                Button(
                    onClick = { onConfirm(selectedDate.atTime(time)) },
                    modifier = Modifier.fillMaxWidth(), enabled = actionsEnabled && enabled,
                ) { Text(stringResource(R.string.org_confirm)) }
            },
        ) {
            WheelTimePicker(initialTime = request.initial.toLocalTime(), onTimeChanged = { time = it })
        }
    }
}
