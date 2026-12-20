package com.dawncourse.feature.settings

import android.content.ClipData
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.DawnUpdateBrandLogo
import com.dawncourse.core.ui.components.rememberDawnTintPressIndication
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.DawnUpdateTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnUpdateSpin
import com.dawncourse.core.ui.theme.rememberDawnUpdatePalette
import kotlinx.coroutines.launch

/** 关于页仅接收展示状态，更新流程由调用方负责。 */
sealed interface SettingsAboutUpdateState {
    data object Idle : SettingsAboutUpdateState
    data object Checking : SettingsAboutUpdateState
    data object UpToDate : SettingsAboutUpdateState
    data class Available(val shortVersion: String) : SettingsAboutUpdateState
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SettingsAboutPage(
    versionName: String,
    qqGroup: String?,
    minHeight: Dp,
    updateState: SettingsAboutUpdateState,
    onShowCurrentVersion: () -> Boolean = { false },
    onCheckUpdate: () -> Unit,
    onRepoClick: () -> Unit,
    onLicenseClick: () -> Unit,
    updateCheckFocusRequester: FocusRequester? = null,
    updateVersionFocusRequester: FocusRequester? = null,
) {
    val palette = rememberDawnUpdatePalette()
    val clipboard = LocalClipboard.current
    val feedback = LocalDawnFeedback.current
    val scope = rememberCoroutineScope()
    val canInteract = LocalSettingsPageInteraction.current
    val copied = stringResource(R.string.about_update_copied)
    val versionLabel = stringResource(R.string.about_update_version_label)
    val showVersionLabel = stringResource(R.string.about_update_show_current)
    val showVersion = { canInteract() && onShowCurrentVersion() }
    val reducedMotion = LocalReducedMotion.current
    Column(Modifier.fillMaxWidth().heightIn(min = minHeight), horizontalAlignment = Alignment.CenterHorizontally) {
        DawnUpdateBrandLogo(Modifier.padding(top = 14.dp).size(80.dp).clip(RoundedCornerShape(DawnUpdateTokens.AboutLogo)))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.settings_navigation_app_name), color = palette.textPrimary, fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
        // 热区在版本行内独立量测，利用原先相邻留白保持 25dp 胶囊的视觉位置。
        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (versionName.isNotBlank()) {
                Box(Modifier.weight(1f, fill = false)
                    .widthIn(min = 48.dp).heightIn(min = 48.dp)
                    .then(updateVersionFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
                    .clip(RoundedCornerShape(50))
                    .semantics { onLongClick(label = showVersionLabel, action = showVersion) }
                    .combinedClickable(enabled = canInteract(), onLongClick = { showVersion() }, onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(versionLabel, versionName)))
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) feedback?.showToast(copied, FeedbackKind.SUCCESS)
                        }
                    }), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.heightIn(min = 25.dp).clip(RoundedCornerShape(50)).background(palette.accentSoft)
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("v$versionName", color = palette.accent, fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text("GPL-3.0", Modifier.clip(RoundedCornerShape(50)).background(palette.surfaceL1)
                .border(1.dp, palette.hairline, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
                color = palette.textSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(stringResource(R.string.about_update_brand_description), color = palette.textSecondary,
            fontSize = 12.5.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        val background = when (updateState) {
            SettingsAboutUpdateState.Idle -> palette.surfaceL1
            SettingsAboutUpdateState.Checking -> palette.surfaceL2
            SettingsAboutUpdateState.UpToDate -> palette.okSoft
            is SettingsAboutUpdateState.Available -> palette.accent
        }
        val foreground = when (updateState) {
            SettingsAboutUpdateState.Idle -> palette.textPrimary
            SettingsAboutUpdateState.Checking -> palette.textSecondary
            SettingsAboutUpdateState.UpToDate -> palette.ok
            is SettingsAboutUpdateState.Available -> palette.accentOn
        }
        val bg by animateColorAsState(background, DawnMotionTokens.quickColorTween(reducedMotion), label = "aboutUpdateBackground")
        val fg by animateColorAsState(foreground, DawnMotionTokens.quickColorTween(reducedMotion), label = "aboutUpdateForeground")
        val checkButtonShape = RoundedCornerShape(DawnUpdateTokens.BarButton)
        val checkInteraction = remember { MutableInteractionSource() }
        val checkEnabled = canInteract() && updateState != SettingsAboutUpdateState.Checking
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .then(updateCheckFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .clickable(
                interactionSource = checkInteraction,
                indication = null,
                enabled = checkEnabled,
                role = Role.Button,
                onClick = onCheckUpdate,
            ),
            contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(checkButtonShape)
                .background(bg)
                .indication(checkInteraction, rememberDawnTintPressIndication(inScrollableContainer = true))
                .border(1.dp, palette.hairline, checkButtonShape),
                contentAlignment = Alignment.Center) {
                AnimatedContent(
                    updateState,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(reducedMotion) },
                    label = "aboutUpdateState",
                ) { state ->
                    val label = when (state) {
                        SettingsAboutUpdateState.Idle -> stringResource(R.string.settings_check_update)
                        SettingsAboutUpdateState.Checking -> stringResource(R.string.about_update_checking)
                        SettingsAboutUpdateState.UpToDate -> stringResource(R.string.about_update_current)
                        is SettingsAboutUpdateState.Available -> stringResource(R.string.about_update_available, state.shortVersion)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        val iconModifier = Modifier.size(16.dp)
                        Icon(
                            if (state == SettingsAboutUpdateState.UpToDate) Icons.Default.Check else Icons.Default.Refresh,
                            null,
                            if (state == SettingsAboutUpdateState.Checking) iconModifier.dawnUpdateSpin() else iconModifier,
                            tint = fg,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(label, color = fg, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
                if (updateState == SettingsAboutUpdateState.Checking && !reducedMotion) {
                    val transition = rememberInfiniteTransition(label = "aboutScan")
                    val position by transition.animateFloat(
                        -0.38f, 1f,
                        infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Restart),
                        label = "aboutScanPosition",
                    )
                    Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp)) {
                        drawRoundRect(
                            palette.accent,
                            topLeft = Offset(size.width * position, 0f),
                            size = Size(size.width * 0.38f, size.height),
                            cornerRadius = CornerRadius(size.height / 2f),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.settings_navigation_project_group), Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 8.dp),
            color = palette.textMuted, fontSize = 12.sp)
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(DawnUpdateTokens.Card)).background(palette.surfaceL1)
            .border(1.dp, palette.hairline, RoundedCornerShape(DawnUpdateTokens.Card))) {
            AboutProjectRow(Icons.Default.Code, stringResource(R.string.sheets_v2_repository), stringResource(R.string.about_update_repository_subtitle), onRepoClick)
            Box(Modifier.fillMaxWidth().padding(start = 62.dp, end = 14.dp).height(1.dp).background(palette.hairline))
            AboutProjectRow(Icons.Default.Description, stringResource(R.string.sheets_v2_license), stringResource(R.string.about_update_license_subtitle), onLicenseClick)
        }
        Text(
            if (qqGroup == null) stringResource(R.string.about_qq_unconfigured)
            else stringResource(R.string.about_qq_group, qqGroup),
            Modifier.fillMaxWidth().padding(top = 16.dp),
            color = palette.textSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.heightIn(min = 24.dp).weight(1f, fill = true))
        Text(stringResource(R.string.about_update_colophon), Modifier.fillMaxWidth(),
            color = palette.textMuted.copy(alpha = 0.82f), fontSize = 11.5.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun AboutProjectRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    val palette = rememberDawnUpdatePalette()
    val enabled = LocalSettingsPageInteraction.current()
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(DawnUpdateTokens.IconTile)).background(palette.surfaceL2)
            .border(1.dp, palette.hairline, RoundedCornerShape(DawnUpdateTokens.IconTile)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(17.dp), tint = palette.textSecondary)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = palette.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = palette.textMuted, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Default.OpenInNew, null, Modifier.size(16.dp), tint = palette.textMuted)
    }
}

@Composable
internal fun SettingsAvailableUpdatePill() {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    DawnStatusPill(
        text = stringResource(R.string.settings_navigation_update_available),
        containerColor = if (dark) Color(0xFF59302D) else Color(0xFFFFDFDA),
        contentColor = if (dark) Color(0xFFFFBCB1) else Color(0xFF7D261B),
    )
}
