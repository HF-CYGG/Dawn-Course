package com.dawncourse.app

import com.dawncourse.core.ui.components.DawnTopBarScaffold
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.ui.components.DawnGlyphPlate
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.tabularNumbers

/** 仅在活动课表已选学期时组成工具作用域。 */
internal fun ActiveTimetableContext.scopeOrNull(): ScheduleScope? =
    semester?.let { ScheduleScope(profile.uuid, it.id) }

/** 统一展示缺学期、文件失效和变更回执，调用方可添加明确的恢复入口。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScopedToolMessage(
    title: String,
    message: String,
    cardTitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    DawnTopBarScaffold(title, onBack) { ScopedToolMessageContent(message, onBack, cardTitle, actionLabel, onAction) }
}

/** 外层已有工具顶栏时可复用消息卡片。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScopedToolMessageContent(
    message: String,
    onBack: () -> Unit,
    cardTitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        DawnGroupCard(contentPadding = PaddingValues(20.dp)) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DawnGlyphPlate(Icons.Rounded.Info, tone = DawnGlyphTone.Neutral, size = 56.dp)
                Text(
                    cardTitle ?: message,
                    Modifier.semantics { heading() },
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium.tabularNumbers(),
                )
                if (cardTitle != null) {
                    Text(
                        message, textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    if (actionLabel != null && onAction != null) {
                        val actionInteraction = remember { MutableInteractionSource() }
                        Button(
                            onClick = onAction,
                            modifier = Modifier.pressScale(actionInteraction, pressedScale = 0.97f),
                            interactionSource = actionInteraction,
                        ) { Text(actionLabel) }
                    }
                    val backInteraction = remember { MutableInteractionSource() }
                    FilledTonalButton(
                        onClick = onBack,
                        modifier = Modifier.pressScale(backInteraction, pressedScale = 0.97f),
                        interactionSource = backInteraction,
                    ) { Text(stringResource(R.string.next_stage_tools_back)) }
                }
            }
        }
    }
}
