package com.dawncourse.feature.settings

import android.content.ClipData
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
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
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.DawnAnimatedCheckIcon
import com.dawncourse.core.ui.components.DawnBrandLogoMode
import com.dawncourse.core.ui.components.DawnRollingText
import com.dawncourse.core.ui.components.DawnToolsAppearance
import com.dawncourse.core.ui.components.DawnUnfold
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
import kotlinx.coroutines.delay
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
    versionCode: Long = 0L,
    firstInstallTimeMillis: Long = 0L,
    lastUpdateTimeMillis: Long = 0L,
) {
    val palette = rememberDawnUpdatePalette()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val feedback = LocalDawnFeedback.current
    val scope = rememberCoroutineScope()
    val canInteract = LocalSettingsPageInteraction.current
    val copied = stringResource(R.string.about_update_copied)
    val versionLabel = stringResource(R.string.about_update_version_label)
    val showVersionLabel = stringResource(R.string.about_update_show_current)
    val showVersion = { canInteract() && onShowCurrentVersion() }
    val reducedMotion = LocalReducedMotion.current
    val arrivalDecision = remember(versionCode) {
        consumeAboutUpgradeArrival(
            context = context,
            currentVersionCode = versionCode,
            currentVersionName = versionName,
            firstInstallTimeMillis = firstInstallTimeMillis,
            lastUpdateTimeMillis = lastUpdateTimeMillis,
        )
    }
    val shouldCelebrateUpgrade = arrivalDecision.shouldCelebrateUpgrade
    var hasLeftIdle by remember(versionCode) {
        mutableStateOf(updateState != SettingsAboutUpdateState.Idle)
    }
    var celebrationPeaked by remember(versionCode) {
        mutableStateOf(!shouldCelebrateUpgrade || reducedMotion)
    }
    LaunchedEffect(updateState) {
        if (updateState != SettingsAboutUpdateState.Idle) {
            hasLeftIdle = true
            celebrationPeaked = true
        }
    }
    LaunchedEffect(shouldCelebrateUpgrade, reducedMotion, celebrationPeaked) {
        // NOTE: 若品牌图标动画被中断而未回调峰值，超时兜底推进状态，防止版本号停留在旧版本。
        if (shouldCelebrateUpgrade && !reducedMotion && !celebrationPeaked) {
            delay(2200L)
            celebrationPeaked = true
        }
    }
    var versionPillPulse by remember(versionCode) { mutableStateOf(false) }
    LaunchedEffect(celebrationPeaked, shouldCelebrateUpgrade, reducedMotion) {
        if (celebrationPeaked && shouldCelebrateUpgrade && !reducedMotion) {
            versionPillPulse = true
            delay(220L)
            versionPillPulse = false
        }
    }
    val versionPillScale by animateFloatAsState(
        targetValue = if (versionPillPulse && !reducedMotion) 1.08f else 1f,
        animationSpec = if (reducedMotion) snap() else DawnMotionTokens.playfulSpring(),
        label = "aboutVersionPillScale",
    )
    val versionPillBorderAlpha by animateFloatAsState(
        targetValue = if (versionPillPulse && !reducedMotion) 0.55f else 0f,
        animationSpec = if (reducedMotion) snap() else DawnMotionTokens.quickFloatTween(reducedMotion),
        label = "aboutVersionPillBorder",
    )
    val logoMode = when (updateState) {
        SettingsAboutUpdateState.Checking -> DawnBrandLogoMode.CHECKING
        SettingsAboutUpdateState.UpToDate -> DawnBrandLogoMode.UP_TO_DATE
        is SettingsAboutUpdateState.Available -> DawnBrandLogoMode.AVAILABLE
        SettingsAboutUpdateState.Idle -> when {
            hasLeftIdle -> DawnBrandLogoMode.IDLE
            shouldCelebrateUpgrade -> DawnBrandLogoMode.JUST_UPDATED
            else -> DawnBrandLogoMode.ENTER
        }
    }
    val displayedVersionName = if (
        shouldCelebrateUpgrade &&
        !celebrationPeaked &&
        !reducedMotion &&
        arrivalDecision.previousVersionName != null
    ) {
        arrivalDecision.previousVersionName
    } else {
        versionName
    }
    Column(Modifier.fillMaxWidth().heightIn(min = minHeight), horizontalAlignment = Alignment.CenterHorizontally) {
        // NOTE: 112dp 画布相对 80dp 图标四周各留 16dp 安全边距，不加 clip 以免裁切外扩光环；上移 2dp 对齐原有视觉基准。
        DawnUpdateBrandLogo(
            modifier = Modifier.offset(y = (-2).dp).size(112.dp),
            mode = logoMode,
            visualSize = 80.dp,
            interactive = canInteract(),
            onCelebrationPeak = { celebrationPeaked = true },
        )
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
                        Modifier.graphicsLayer {
                            scaleX = versionPillScale
                            scaleY = versionPillScale
                        }
                            .heightIn(min = 25.dp)
                            .clip(RoundedCornerShape(50))
                            .background(palette.accentSoft)
                            .border(1.dp, palette.accent.copy(alpha = versionPillBorderAlpha), RoundedCornerShape(50))
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (shouldCelebrateUpgrade && arrivalDecision.previousVersionName != null) {
                            // NOTE: 设置页未全局包裹 DawnToolsAppearance，仅在版本滚动处局部启用以播放滚字过渡。
                            DawnToolsAppearance {
                                DawnRollingText(
                                    text = "v$displayedVersionName",
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = palette.accent,
                                )
                            }
                        } else {
                            Text("v$versionName", color = palette.accent, fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Text("GPL-3.0", Modifier.clip(RoundedCornerShape(50)).background(palette.surfaceL1)
                .border(1.dp, palette.hairline, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 5.dp),
                color = palette.textSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
        }
        if (shouldCelebrateUpgrade && versionName.isNotBlank()) {
            DawnUnfold(expanded = celebrationPeaked) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp, bottom = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(palette.okSoft)
                        .border(1.dp, palette.ok.copy(alpha = 0.24f), RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.about_update_just_updated, versionName),
                        color = palette.ok,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
        val checkingProgress = if (updateState == SettingsAboutUpdateState.Checking && !reducedMotion) {
            val transition = rememberInfiniteTransition(label = "aboutScan")
            val position by transition.animateFloat(
                -0.38f, 1f,
                infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Restart),
                label = "aboutScanPosition",
            )
            position
        } else {
            null
        }
        val isAvailable = updateState is SettingsAboutUpdateState.Available
        val availableShine = remember { Animatable(-0.45f) }
        LaunchedEffect(isAvailable, reducedMotion) {
            if (isAvailable && !reducedMotion) {
                availableShine.snapTo(-0.45f)
                availableShine.animateTo(
                    targetValue = 1.45f,
                    animationSpec = tween(durationMillis = 760, easing = FastOutSlowInEasing),
                )
            } else {
                availableShine.snapTo(-0.45f)
            }
        }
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
                        if (state == SettingsAboutUpdateState.UpToDate) {
                            DawnAnimatedCheckIcon(
                                tint = fg,
                                modifier = iconModifier,
                                animateOnEnter = !reducedMotion,
                            )
                        } else {
                            Icon(
                                Icons.Default.Refresh,
                                null,
                                if (state == SettingsAboutUpdateState.Checking) iconModifier.dawnUpdateSpin() else iconModifier,
                                tint = fg,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        if (state == SettingsAboutUpdateState.Checking && checkingProgress != null) {
                            var shimmerWidthPx by remember { mutableFloatStateOf(0f) }
                            val shimmerBrush = if (shimmerWidthPx > 0f) {
                                // 与底部扫描条复用同一时钟，映射柔和文字扫光位置。
                                val normalized = ((checkingProgress + 0.38f) / 1.38f).coerceIn(0f, 1f)
                                val center = shimmerWidthPx * (-0.25f + normalized * 1.5f)
                                val halfWidth = (shimmerWidthPx * 0.32f).coerceAtLeast(1f)
                                Brush.linearGradient(
                                    colors = listOf(fg, palette.textPrimary, fg),
                                    start = Offset(center - halfWidth, 0f),
                                    end = Offset(center + halfWidth, 0f),
                                )
                            } else {
                                null
                            }
                            Text(
                                text = label,
                                modifier = Modifier.onSizeChanged { shimmerWidthPx = it.width.toFloat() },
                                color = if (shimmerBrush != null) Color.Unspecified else fg,
                                style = LocalTextStyle.current.copy(
                                    brush = shimmerBrush,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        } else {
                            Text(label, color = fg, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        }
                    }
                }
                if (checkingProgress != null) {
                    Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp)) {
                        drawRoundRect(
                            palette.accent,
                            topLeft = Offset(size.width * checkingProgress, 0f),
                            size = Size(size.width * 0.38f, size.height),
                            cornerRadius = CornerRadius(size.height / 2f),
                        )
                    }
                }
                if (isAvailable && !reducedMotion) {
                    Canvas(Modifier.matchParentSize()) {
                        val progress = availableShine.value
                        if (progress !in -0.44f..1.44f) return@Canvas
                        val bandWidth = size.width * 0.28f
                        val startX = size.width * progress - bandWidth * 0.5f
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.White.copy(alpha = 0.26f),
                                    Color.Transparent,
                                ),
                                start = Offset(startX, 0f),
                                end = Offset(startX + bandWidth, size.height),
                            ),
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
