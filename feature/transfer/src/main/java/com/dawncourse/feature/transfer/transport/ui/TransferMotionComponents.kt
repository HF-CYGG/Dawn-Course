package com.dawncourse.feature.transfer.transport.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnRollingNumberText
import com.dawncourse.core.ui.components.dawnGlyphColors
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

private const val STAGE_WEIGHT_MS = 320
private const val TOP_GLOW_TRANSITION_MS = 360
private const val RECEIPT_TRACK_MS = 320
private const val SUCCESS_TRIM_MS = 380
private const val SUCCESS_BURST_MS = 650
private const val SHAKE_DURATION_MS = 240
private const val CONNECT_SPIN_DEG_PER_SEC = 210f
private const val CONNECT_ALIGN_RATE = 12f
private const val MAX_FRAME_DT_SEC = 0.05f
private const val TWO_PI = (2.0 * PI).toFloat()

/** 互传中央舞台的动效状态，所有图层通过连续权重混合过渡。 */
internal enum class TransferStageMode {
    /** 静置待命态。 */
    IDLE,
    /** 发送端向外扩散声纳波纹与柔和扫描扇形。 */
    SONAR_OUT,
    /** 接收端向心收敛雷达波纹与反向扫描扇形。 */
    RADAR_IN,
    /** 握手旋转尾迹弧，进入 `PROGRESS` 时旋正至 `-90°` 长成进度环。 */
    CONNECTING,
    /** 精确阻尼环形进度、中心滚轮百分比与定向数据微尘流。 */
    PROGRESS,
    /** 排队或等待解锁的虚线呼吸环。 */
    WARNING,
    /** 异常红环并触发阻尼微抖。 */
    ERROR,
    /** 满环弹性闭合、单次放射微粒与一笔勾勒对勾。 */
    SUCCESS,
    /** NFC 双机静置轮廓。 */
    NFC_IDLE,
    /** NFC 双机背面靠近呼吸与感应波弧。 */
    NFC_WAITING,
    /** NFC 双机分离并展示琥珀虚线重贴提示。 */
    NFC_INTERRUPTED,
}

/** 中央舞台图标语义，独立于具体传输协议实现。 */
internal enum class TransferHeroGlyph {
    /** 局域网 Wi-Fi。 */
    WIFI,
    /** 蓝牙直连。 */
    BLUETOOTH,
    /** NFC 贴碰。 */
    NFC,
    /** 离线二维码。 */
    QR,
    /** 完整性或加密校验。 */
    SHIELD,
    /** 口令保护待解锁。 */
    LOCK,
    /** 异常或中断提示。 */
    ERROR,
    /** 传输完成确认。 */
    CHECK,
}

/** 互传动效原语的语义色调，映射至设计系统共享色阶。 */
internal enum class TransferTone {
    /** 主色调（连接、发送中）。 */
    PRIMARY,
    /** 青绿色（就绪、已校验、已完成）。 */
    TEAL,
    /** 琥珀色（等待、提醒、NFC 重贴）。 */
    AMBER,
    /** 错误红（失败、校验拒绝）。 */
    ERROR,
}

/** 灵动状态胶囊前导指示器的视觉模式。 */
internal enum class TransferPillKind {
    /** 静态语义圆点。 */
    DOT,
    /** 呼吸脉动圆点。 */
    BREATHE,
    /** 旋转进度弧。 */
    SPIN,
    /** 完成对勾。 */
    CHECK,
    /** 警示标点。 */
    WARN,
}

/**
 * 互传中央舞台的不可变展示规格。
 *
 * 仅承载纯 UI 渲染参数，不引用 ViewModel 或传输协议状态。
 *
 * @property mode 当前舞台动效模式。
 * @property glyph 非进度、非成功且非 NFC 双机态下显示的中心图标。
 * @property tone 舞台主语义色调。
 * @property pillKind 灵动状态胶囊前导指示形态。
 * @property pillText 状态胶囊短文案。
 * @property title 舞台主标题（携带 `LiveRegionMode.Polite` 读屏播报）。
 * @property subtitle 舞台副标题说明。
 * @property isSending `true` 表示发送方向（微尘向外），`false` 表示接收方向（微尘向内）。
 * @property progress 归一化传输进度，取值范围 `[0f, 1f]`。
 */
@Immutable
internal data class TransferHeroSpec(
    val mode: TransferStageMode,
    val glyph: TransferHeroGlyph,
    val tone: TransferTone,
    val pillKind: TransferPillKind,
    val pillText: String,
    val title: String,
    val subtitle: String,
    val isSending: Boolean,
    val progress: Float = 0f,
)

/**
 * 互传中央动效舞台。
 *
 * 使用全图层连续权重插值实现跨状态无硬切变形，仅在 `Canvas` 与 `graphicsLayer`
 * 的 Draw 阶段读取逐帧相位与权重，避免 120Hz 动画帧触发外层重组。
 * 减弱动态效果开启时关闭循环波纹、位移与粒子，仅保留静态或短时淡入淡出状态。
 *
 * @param spec 当前舞台的不可变展示描述。
 * @param modifier 外部布局修饰符。
 */
@Composable
internal fun TransferHeroStage(
    spec: TransferHeroSpec,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val haptic = LocalHapticFeedback.current
    val targetAccent = rememberTransferAccentColor(spec.tone)
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "heroAccent",
    )

    val isNfcMode = spec.mode == TransferStageMode.NFC_IDLE ||
        spec.mode == TransferStageMode.NFC_WAITING ||
        spec.mode == TransferStageMode.NFC_INTERRUPTED

    val sonarOutW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.SONAR_OUT) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "sonarOutW",
    )
    val radarInW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.RADAR_IN) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "radarInW",
    )
    val connectW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.CONNECTING) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "connectW",
    )
    val progressW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.PROGRESS) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "progressW",
    )
    val warningW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.WARNING) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "warningW",
    )
    val errorW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.ERROR) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "errorW",
    )
    val successW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.SUCCESS) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "successW",
    )
    val nfcDualW = animateFloatAsState(
        targetValue = if (isNfcMode) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "nfcDualW",
    )
    val nfcWaitW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.NFC_WAITING) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "nfcWaitW",
    )
    val nfcInterruptW = animateFloatAsState(
        targetValue = if (spec.mode == TransferStageMode.NFC_INTERRUPTED) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "nfcInterruptW",
    )
    val baseCircleW = animateFloatAsState(
        targetValue = if (isNfcMode) 0f else 1f,
        animationSpec = if (reducedMotion) snap() else tween(STAGE_WEIGHT_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "baseCircleW",
    )

    // NOTE: 双机间距按 36dp 机身宽度留白，确保等待态呼吸靠近不重叠、中断态明显分离。
    val targetNfcGap = when (spec.mode) {
        TransferStageMode.NFC_IDLE -> 1.0f
        TransferStageMode.NFC_WAITING -> 0.78f
        TransferStageMode.NFC_INTERRUPTED -> 1.38f
        else -> 0.0f
    }
    val nfcGapFactor = animateFloatAsState(
        targetValue = targetNfcGap,
        animationSpec = if (reducedMotion) snap() else DawnMotionTokens.smoothSpring(),
        label = "nfcGapFactor",
    )

    val clampedProgress = spec.progress.coerceIn(0f, 1f)
    val animatedProgress = animateFloatAsState(
        targetValue = clampedProgress,
        animationSpec = if (reducedMotion) snap() else DawnMotionTokens.unfoldSpring(),
        label = "heroProgress",
    )

    val elapsedSec = remember { mutableFloatStateOf(0f) }
    val connectAngleDeg = remember { mutableFloatStateOf(-90f) }

    val needsContinuousFrame by remember(reducedMotion) {
        derivedStateOf {
            !reducedMotion && (
                sonarOutW.value > 0.01f ||
                    radarInW.value > 0.01f ||
                    connectW.value > 0.01f ||
                    progressW.value > 0.01f ||
                    warningW.value > 0.01f ||
                    nfcDualW.value > 0.01f
                )
        }
    }

    LaunchedEffect(needsContinuousFrame, spec.mode) {
        if (!needsContinuousFrame) {
            if (spec.mode != TransferStageMode.CONNECTING) {
                connectAngleDeg.floatValue = -90f
            }
            return@LaunchedEffect
        }
        var lastNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos < 0L) 0f else {
                    ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_DT_SEC)
                }
                lastNanos = frameNanos
                elapsedSec.floatValue += dt
                if (spec.mode == TransferStageMode.CONNECTING) {
                    connectAngleDeg.floatValue = wrapAngle360(connectAngleDeg.floatValue + dt * CONNECT_SPIN_DEG_PER_SEC)
                } else {
                    // 离开握手态后按最短角差收敛至正上方 -90°，实现加载弧无缝长成进度环。
                    val delta = shortestAngleDelta(connectAngleDeg.floatValue, -90f)
                    if (kotlin.math.abs(delta) > 0.15f) {
                        connectAngleDeg.floatValue += delta * (1f - exp(-dt * CONNECT_ALIGN_RATE))
                    } else {
                        connectAngleDeg.floatValue = -90f
                    }
                }
            }
        }
    }

    val successTrim = remember { Animatable(0f) }
    val successBurst = remember { Animatable(0f) }
    var previousMode by remember { mutableStateOf<TransferStageMode?>(null) }
    var shakeKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(spec.mode, reducedMotion) {
        val prev = previousMode
        previousMode = spec.mode

        if (spec.mode == TransferStageMode.SUCCESS) {
            if (prev != null && prev != TransferStageMode.SUCCESS) {
                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            }
            if (reducedMotion) {
                successTrim.snapTo(1f)
                successBurst.snapTo(1f)
            } else {
                successTrim.snapTo(0f)
                successBurst.snapTo(0f)
                successTrim.animateTo(1f, tween(SUCCESS_TRIM_MS, easing = DawnMotionTokens.EaseOutStrong))
                successBurst.animateTo(1f, tween(SUCCESS_BURST_MS, easing = DawnMotionTokens.EaseOutStrong))
            }
        } else {
            successTrim.snapTo(0f)
            successBurst.snapTo(0f)
        }

        if ((spec.mode == TransferStageMode.ERROR || spec.mode == TransferStageMode.NFC_INTERRUPTED) &&
            prev != spec.mode
        ) {
            shakeKey += 1
        }
    }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val errorAccent = MaterialTheme.colorScheme.error
    val amberAccent = rememberTransferAccentColor(TransferTone.AMBER)
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f) }
    val nfcDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f) }
    val checkPath = remember { Path() }
    val trimPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }
    val percentInt = (clampedProgress * 100f).roundToInt()

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TransferInvalidShakeBox(shakeKey = shakeKey) {
            Box(
                modifier = Modifier
                    .size(216.dp)
                    .semantics {
                        contentDescription = spec.title
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val time = elapsedSec.floatValue
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val maxRadius = size.minDimension * 0.48f
                    val ringRadius = size.minDimension * 0.30f
                    val coreRadius = size.minDimension * 0.24f

                    drawStageBackdrop(
                        center = center,
                        maxRadius = maxRadius,
                        accent = accent,
                        blockColor = surfaces.block,
                        isDark = isDark,
                        baseW = baseCircleW.value,
                    )

                    val sOut = sonarOutW.value
                    if (sOut > 0.005f) {
                        drawSonarOrRadar(
                            center = center,
                            innerRadius = coreRadius,
                            outerRadius = maxRadius,
                            accent = accent,
                            time = time,
                            weight = sOut,
                            outward = true,
                            reducedMotion = reducedMotion,
                        )
                    }

                    val rIn = radarInW.value
                    if (rIn > 0.005f) {
                        drawSonarOrRadar(
                            center = center,
                            innerRadius = coreRadius,
                            outerRadius = maxRadius,
                            accent = accent,
                            time = time,
                            weight = rIn,
                            outward = false,
                            reducedMotion = reducedMotion,
                        )
                    }

                    val baseW = baseCircleW.value
                    if (baseW > 0.005f) {
                        drawCoreMedallion(
                            center = center,
                            coreRadius = coreRadius,
                            ringRadius = ringRadius,
                            insetColor = surfaces.inset,
                            blockColor = surfaces.block,
                            accent = accent,
                            weight = baseW,
                            isDark = isDark,
                        )
                    }

                    val cW = connectW.value
                    val pW = progressW.value
                    if (cW > 0.005f || pW > 0.005f) {
                        drawConnectAndProgressRings(
                            center = center,
                            ringRadius = ringRadius,
                            maxRadius = maxRadius,
                            trackColor = surfaces.inset,
                            accent = accent,
                            connectW = cW,
                            progressW = pW,
                            progress = animatedProgress.value,
                            connectAngle = connectAngleDeg.floatValue,
                            time = time,
                            isSending = spec.isSending,
                            reducedMotion = reducedMotion,
                        )
                    }

                    val wW = warningW.value
                    if (wW > 0.005f) {
                        drawWarningRing(
                            center = center,
                            ringRadius = ringRadius,
                            accent = amberAccent,
                            time = time,
                            weight = wW,
                            dashEffect = dashEffect,
                            reducedMotion = reducedMotion,
                        )
                    }

                    val eW = errorW.value
                    if (eW > 0.005f) {
                        drawErrorRing(
                            center = center,
                            ringRadius = ringRadius,
                            coreRadius = coreRadius,
                            errorColor = errorAccent,
                            weight = eW,
                        )
                    }

                    val okW = successW.value
                    if (okW > 0.005f) {
                        drawSuccessRingAndCheck(
                            center = center,
                            ringRadius = ringRadius,
                            maxRadius = maxRadius,
                            accent = accent,
                            weight = okW,
                            trim = successTrim.value,
                            burst = successBurst.value,
                            checkPath = checkPath,
                            trimPath = trimPath,
                            pathMeasure = pathMeasure,
                        )
                    }

                    val nW = nfcDualW.value
                    if (nW > 0.005f) {
                        drawNfcDualPhones(
                            center = center,
                            accent = accent,
                            amberAccent = amberAccent,
                            phoneFill = surfaces.inset,
                            phoneSurface = surfaces.block,
                            onSurface = surfaces.onSurface,
                            time = time,
                            weight = nW,
                            waitW = nfcWaitW.value,
                            interruptW = nfcInterruptW.value,
                            gapFactor = nfcGapFactor.value,
                            dashEffect = nfcDashEffect,
                            reducedMotion = reducedMotion,
                        )
                    }
                }

                // 中心图标层：进入进度、成功或 NFC 双机态时平滑缩小淡出。
                Icon(
                    imageVector = spec.glyph.toIcon(),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier
                        .size(38.dp)
                        .graphicsLayer {
                            val hide = maxOf(progressW.value, successW.value, nfcDualW.value)
                            val vis = (1f - hide).coerceIn(0f, 1f)
                            alpha = vis
                            val scale = 0.82f + 0.18f * vis
                            scaleX = scale
                            scaleY = scale
                        },
                )

                // 中心进度叠层：仅在 progressW > 0 时呈现，数字等宽滚动无横向抖动。
                Column(
                    modifier = Modifier.graphicsLayer {
                        val vis = progressW.value.coerceIn(0f, 1f)
                        alpha = vis
                        val scale = 0.86f + 0.14f * vis
                        scaleX = scale
                        scaleY = scale
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val percentFormat = stringResource(R.string.transfer_motion_percent, percentInt)
                    DawnRollingNumberText(
                        value = percentInt,
                        format = { value ->
                            if (value == percentInt) percentFormat else "$value%"
                        },
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold).tabularNumbers(),
                        color = surfaces.onSurface,
                    )
                    Text(
                        text = stringResource(
                            if (spec.isSending) R.string.transfer_motion_sending else R.string.transfer_motion_receiving,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        TransferLiveStatusPill(
            kind = spec.pillKind,
            text = spec.pillText,
            tone = spec.tone,
        )

        AnimatedContent(
            targetState = spec.title to spec.subtitle,
            transitionSpec = { DawnMotionTokens.cardTabTransform(reducedMotion) },
            label = "heroTitleCopy",
        ) { (title, subtitle) ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = surfaces.onSurface,
                    textAlign = TextAlign.Center,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * NFC 顶部极光感应层，贴合 `Scaffold` 内容顶缘绘制。
 *
 * 仅在 Draw 阶段绘制柔和极光与双圈细弧波，不拦截任何触控事件。
 * 减弱动态效果开启时仅呈现极淡静态柔光。
 *
 * @param active 是否激活显示顶部感应层。
 * @param tone 感应层语义色调。
 * @param modifier 外部布局修饰符。
 */
@Composable
internal fun TransferNfcTopGlowOverlay(
    active: Boolean,
    tone: TransferTone,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val targetAccent = rememberTransferAccentColor(tone)
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "nfcGlowAccent",
    )
    val visibility = animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(TOP_GLOW_TRANSITION_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "nfcGlowVisibility",
    )
    val phaseSec = remember { mutableFloatStateOf(0f) }
    val shouldAnimate by remember(reducedMotion) {
        derivedStateOf { !reducedMotion && visibility.value > 0.01f }
    }

    LaunchedEffect(shouldAnimate) {
        if (!shouldAnimate) return@LaunchedEffect
        var lastNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos < 0L) 0f else {
                    ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_DT_SEC)
                }
                lastNanos = frameNanos
                phaseSec.floatValue += dt
            }
        }
    }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(140.dp),
    ) {
        val vis = visibility.value
        if (vis <= 0.005f) return@Canvas

        val origin = Offset(size.width / 2f, 0f)
        val glowRadius = size.width * 0.62f
        val peakAlpha = (if (isDark) 0.24f else 0.16f) * vis * if (reducedMotion) 0.55f else 1f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = peakAlpha), Color.Transparent),
                center = origin,
                radius = glowRadius,
            ),
            radius = glowRadius,
            center = origin,
        )

        if (!reducedMotion) {
            val t = phaseSec.floatValue
            repeat(2) { index ->
                val cycle = ((t * 0.52f + index * 0.5f) % 1f)
                val arcRadius = size.height * (0.28f + cycle * 0.72f)
                val arcAlpha = (1f - cycle) * (1f - cycle) * 0.30f * vis
                drawArc(
                    color = accent.copy(alpha = arcAlpha),
                    startAngle = 0f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(origin.x - arcRadius, origin.y - arcRadius),
                    size = Size(arcRadius * 2f, arcRadius * 2f),
                    style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
    }
}

/**
 * 互传胶囊进度条卡片。
 *
 * 使用 `surfaces.block` 圆角子块包裹无边框轨道；填充条宽度与语义色平滑过渡，
 * 未完成且非减弱动效时绘制柔和水平微流光。右侧文案强制开启等宽数字。
 *
 * @param progress 归一化进度值 `[0f, 1f]`。
 * @param leftLabel 左侧状态说明文案。
 * @param rightLabel 右侧进度或速率文案（等宽数字对齐）。
 * @param tone 填充条语义色调。
 * @param completed 是否已完成；为 `true` 时淡出水平微流光。
 * @param modifier 外部布局修饰符。
 */
@Composable
internal fun TransferProgressBar(
    progress: Float,
    leftLabel: String,
    rightLabel: String,
    tone: TransferTone = TransferTone.PRIMARY,
    completed: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val targetProgress = progress.coerceIn(0f, 1f)
    val animatedProgress = animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = if (reducedMotion) snap() else DawnMotionTokens.unfoldSpring(),
        label = "barProgress",
    )
    val targetAccent = rememberTransferAccentColor(tone)
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "barAccent",
    )
    val shimmerAlpha = animateFloatAsState(
        targetValue = if (!completed && !reducedMotion && targetProgress in 0.001f..0.999f) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(240, easing = DawnMotionTokens.EaseOutStrong),
        label = "barShimmerAlpha",
    )
    val shimmerPhase = remember { mutableFloatStateOf(0f) }
    val shouldShimmer by remember(reducedMotion) {
        derivedStateOf { !reducedMotion && shimmerAlpha.value > 0.01f }
    }

    LaunchedEffect(shouldShimmer) {
        if (!shouldShimmer) return@LaunchedEffect
        var lastNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos < 0L) 0f else {
                    ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_DT_SEC)
                }
                lastNanos = frameNanos
                shimmerPhase.floatValue = (shimmerPhase.floatValue + dt * 0.85f) % 1f
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = leftLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = surfaces.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = rightLabel,
                    style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1,
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(CircleShape),
            ) {
                val trackCorner = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(color = surfaces.inset, cornerRadius = trackCorner)

                val fillWidth = (size.width * animatedProgress.value.coerceIn(0f, 1f))
                if (fillWidth <= 0.5f) return@Canvas

                drawRoundRect(
                    color = accent,
                    size = Size(fillWidth, size.height),
                    cornerRadius = trackCorner,
                )

                val sAlpha = shimmerAlpha.value
                if (sAlpha > 0.01f && fillWidth > size.height) {
                    val bandWidth = (fillWidth * 0.45f).coerceAtLeast(36.dp.toPx())
                    val startX = -bandWidth + (fillWidth + bandWidth * 2f) * shimmerPhase.floatValue
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = 0.28f * sAlpha),
                                Color.Transparent,
                            ),
                            startX = startX,
                            endX = startX + bandWidth,
                        ),
                        size = Size(fillWidth, size.height),
                        cornerRadius = trackCorner,
                    )
                }
            }
        }
    }
}

/**
 * 接收端持久化四步回执时间线。
 *
 * 依次展示 `已传输`、`已接收`、`已校验 / 待解锁 / 已拒绝`、`已导入` 四个阶段，
 * 连接轨道通过 `scaleX` 从左向右注满，节点圆点原地平滑变色与缩放。
 *
 * @param activeStep 当前激活步骤索引（0-based，建议取值 `0..3`）。
 * @param locked 为 `true` 时将第 3 节点显示为“待解锁”锁图标。
 * @param rejected 为 `true` 时将当前步骤标红并提示“已拒绝”。
 * @param modifier 外部布局修饰符。
 */
@Composable
internal fun TransferReceiptTimeline(
    activeStep: Int,
    locked: Boolean = false,
    rejected: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val clampedStep = activeStep.coerceIn(0, 3)
    val errorColor = MaterialTheme.colorScheme.error
    val tealColor = rememberTransferAccentColor(TransferTone.TEAL)
    val amberColor = rememberTransferAccentColor(TransferTone.AMBER)

    val labels = listOf(
        stringResource(R.string.transfer_motion_step_sent),
        stringResource(R.string.transfer_motion_step_received),
        when {
            rejected && clampedStep == 2 -> stringResource(R.string.transfer_motion_step_rejected)
            locked -> stringResource(R.string.transfer_motion_step_locked)
            else -> stringResource(R.string.transfer_motion_step_verified)
        },
        if (rejected && clampedStep >= 3) {
            stringResource(R.string.transfer_motion_step_rejected)
        } else {
            stringResource(R.string.transfer_motion_step_imported)
        },
    )

    val rejectedIndex = if (rejected) clampedStep else -1

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.transfer_motion_receipt_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                for (index in 0..3) {
                    val isRejectedNode = index == rejectedIndex
                    val isLockedNode = locked && index == 2 && !isRejectedNode
                    val isCompletedNode = !isRejectedNode && !isLockedNode && (
                        index < clampedStep || (index == clampedStep && clampedStep == 3) || (index == clampedStep && !locked && index <= 2)
                        )
                    val targetColor = when {
                        isRejectedNode -> errorColor
                        isLockedNode -> amberColor
                        isCompletedNode -> tealColor
                        else -> surfaces.inset
                    }
                    val nodeColor by animateColorAsState(
                        targetValue = targetColor,
                        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
                        label = "receiptNodeColor$index",
                    )
                    val nodeScale by animateFloatAsState(
                        targetValue = if (index == clampedStep) 1.08f else 1f,
                        animationSpec = if (reducedMotion) snap() else DawnMotionTokens.playfulSpring(),
                        label = "receiptNodeScale$index",
                    )

                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) {
                            // 左侧连接轨道
                            if (index > 0) {
                                val trackFill = animateFloatAsState(
                                    targetValue = if (clampedStep >= index) 1f else 0f,
                                    animationSpec = if (reducedMotion) snap() else tween(RECEIPT_TRACK_MS, easing = DawnMotionTokens.EaseOutStrong),
                                    label = "receiptTrackLeft$index",
                                )
                                val trackTint = when {
                                    rejectedIndex == index -> errorColor
                                    locked && index == 2 -> amberColor
                                    else -> tealColor
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.5f)
                                        .height(3.dp)
                                        .align(Alignment.CenterStart)
                                        .background(surfaces.inset, CircleShape),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                scaleX = trackFill.value
                                                transformOrigin = TransformOrigin(0f, 0.5f)
                                            }
                                            .background(trackTint, CircleShape),
                                    )
                                }
                            }
                            // 右侧连接轨道
                            if (index < 3) {
                                val trackFill = animateFloatAsState(
                                    targetValue = if (clampedStep > index) 1f else 0f,
                                    animationSpec = if (reducedMotion) snap() else tween(RECEIPT_TRACK_MS, easing = DawnMotionTokens.EaseOutStrong),
                                    label = "receiptTrackRight$index",
                                )
                                val trackTint = when {
                                    rejectedIndex == index + 1 -> errorColor
                                    locked && index + 1 == 2 -> amberColor
                                    else -> tealColor
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.5f)
                                        .height(3.dp)
                                        .align(Alignment.CenterEnd)
                                        .background(surfaces.inset, CircleShape),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                scaleX = trackFill.value
                                                transformOrigin = TransformOrigin(0f, 0.5f)
                                            }
                                            .background(trackTint, CircleShape),
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .graphicsLayer {
                                        scaleX = nodeScale
                                        scaleY = nodeScale
                                    }
                                    .background(nodeColor, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                // NOTE: 暗色主题下 teal/amber 语义色明度较高，必须按节点底色亮度切换深浅前景以保对比度。
                                val contentColor = when {
                                    !isRejectedNode && !isLockedNode && !isCompletedNode ->
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    targetColor.luminance() > 0.5f -> surfaces.page
                                    else -> Color.White
                                }
                                when {
                                    isRejectedNode -> Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = null,
                                        tint = contentColor,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    isLockedNode -> Icon(
                                        Icons.Rounded.Lock,
                                        contentDescription = null,
                                        tint = contentColor,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    isCompletedNode -> Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = contentColor,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    else -> Text(
                                        text = "${index + 1}",
                                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                                        color = contentColor,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        Text(
                            text = labels[index],
                            style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                            color = when {
                                isRejectedNode -> errorColor
                                index <= clampedStep -> surfaces.onSurface
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            fontWeight = if (index == clampedStep) FontWeight.SemiBold else FontWeight.Normal,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 蓝牙广播接收端 `36.dp` 环形微进度指示器。
 *
 * Draw 阶段绘制底槽与进度弧，中心展示等宽整数百分比、完成对勾或错误标记。
 *
 * @param progress 归一化接收进度 `[0f, 1f]`。
 * @param completed 是否已完成。
 * @param rejected 是否被拒绝或失败。
 * @param modifier 外部布局修饰符。
 */
@Composable
internal fun TransferBlePeerRing(
    progress: Float,
    completed: Boolean,
    rejected: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val clamped = if (completed && !rejected) 1f else progress.coerceIn(0f, 1f)
    val animatedProgress = animateFloatAsState(
        targetValue = clamped,
        animationSpec = if (reducedMotion) snap() else DawnMotionTokens.unfoldSpring(),
        label = "blePeerProgress",
    )
    val tone = when {
        rejected -> TransferTone.ERROR
        completed -> TransferTone.TEAL
        else -> TransferTone.PRIMARY
    }
    val targetAccent = rememberTransferAccentColor(tone)
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "blePeerAccent",
    )
    val percent = (clamped * 100f).roundToInt()

    Box(
        modifier = modifier.size(36.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 2.6.dp.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(size.width - strokePx, size.height - strokePx)
            drawArc(
                color = surfaces.inset,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            val sweep = animatedProgress.value.coerceIn(0f, 1f) * 360f
            if (sweep > 0.5f) {
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }

        when {
            rejected -> Icon(
                imageVector = Icons.Rounded.PriorityHigh,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
            completed -> Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
            else -> Text(
                text = stringResource(R.string.transfer_motion_percent, percent),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.sp,
                    lineHeight = 10.sp,
                    letterSpacing = (-0.2).sp,
                    fontWeight = FontWeight.SemiBold,
                ).tabularNumbers(),
                color = surfaces.onSurface,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * 校验失败或连接中断时的阻尼微抖容器。
 *
 * 当 [shakeKey] 变化且大于 `0` 时触发轻触觉反馈（`HapticFeedbackType.Reject`）；
 * 非减弱动效模式下叠加 `±6.dp / 240ms` Draw 阶段水平阻尼位移。
 *
 * @param shakeKey 触发递增键；仅在变化且 `> 0` 时播放一次微抖与触觉。
 * @param modifier 外部布局修饰符。
 * @param content 被包裹的内容。
 */
@Composable
internal fun TransferInvalidShakeBox(
    shakeKey: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val haptic = LocalHapticFeedback.current
    val amplitudePx = with(LocalDensity.current) { 6.dp.toPx() }
    val shakeOffset = remember { Animatable(0f) }

    LaunchedEffect(shakeKey) {
        if (shakeKey <= 0) {
            shakeOffset.snapTo(0f)
            return@LaunchedEffect
        }
        haptic.performHapticFeedback(HapticFeedbackType.Reject)
        if (!reducedMotion) {
            shakeOffset.snapTo(0f)
            shakeOffset.animateTo(
                targetValue = 0f,
                animationSpec = keyframes {
                    durationMillis = SHAKE_DURATION_MS
                    0f at 0
                    -amplitudePx at 40
                    amplitudePx at 85
                    -amplitudePx * 0.6f at 135
                    amplitudePx * 0.4f at 185
                    0f at SHAKE_DURATION_MS
                },
            )
        } else {
            shakeOffset.snapTo(0f)
        }
    }

    Box(
        modifier = modifier.graphicsLayer {
            translationX = shakeOffset.value
        },
    ) {
        content()
    }
}

/** 灵动状态胶囊，按 [kind] 呈现呼吸点、旋转弧、对勾或警示点。 */
@Composable
private fun TransferLiveStatusPill(
    kind: TransferPillKind,
    text: String,
    tone: TransferTone,
) {
    val reducedMotion = LocalReducedMotion.current
    val glyphColors = dawnGlyphColors(tone.toGlyphTone())
    val containerColor by animateColorAsState(
        targetValue = glyphColors.containerColor,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "pillContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = glyphColors.contentColor,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "pillContent",
    )
    val phaseSec = remember { mutableFloatStateOf(0f) }
    val shouldLoop = !reducedMotion && (kind == TransferPillKind.BREATHE || kind == TransferPillKind.SPIN)

    LaunchedEffect(shouldLoop) {
        if (!shouldLoop) {
            phaseSec.floatValue = 0f
            return@LaunchedEffect
        }
        var lastNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos < 0L) 0f else {
                    ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_DT_SEC)
                }
                lastNanos = frameNanos
                phaseSec.floatValue += dt
            }
        }
    }

    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (kind) {
                TransferPillKind.DOT -> {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(contentColor, CircleShape),
                    )
                }
                TransferPillKind.BREATHE -> {
                    Canvas(modifier = Modifier.size(10.dp)) {
                        val pulse = if (reducedMotion) 1f else 0.5f + 0.5f * sin(phaseSec.floatValue * 4.2f)
                        drawCircle(
                            color = contentColor.copy(alpha = 0.24f + 0.22f * pulse),
                            radius = size.minDimension * (0.34f + 0.16f * pulse),
                        )
                        drawCircle(
                            color = contentColor,
                            radius = size.minDimension * 0.28f,
                        )
                    }
                }
                TransferPillKind.SPIN -> {
                    Canvas(modifier = Modifier.size(11.dp)) {
                        val stroke = 1.8.dp.toPx()
                        val inset = stroke / 2f
                        val arcSize = Size(size.width - stroke, size.height - stroke)
                        val start = if (reducedMotion) -90f else (phaseSec.floatValue * 360f) % 360f
                        drawArc(
                            color = contentColor.copy(alpha = 0.25f),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = stroke),
                        )
                        drawArc(
                            color = contentColor,
                            startAngle = start,
                            sweepAngle = 115f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Round),
                        )
                    }
                }
                TransferPillKind.CHECK -> {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(13.dp),
                    )
                }
                TransferPillKind.WARN -> {
                    Icon(
                        imageVector = Icons.Rounded.PriorityHigh,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun DrawScope.drawStageBackdrop(
    center: Offset,
    maxRadius: Float,
    accent: Color,
    blockColor: Color,
    isDark: Boolean,
    baseW: Float,
) {
    val haloAlpha = (if (isDark) 0.14f else 0.10f) * (0.4f + 0.6f * baseW)
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = haloAlpha), Color.Transparent),
            center = center,
            radius = maxRadius,
        ),
        radius = maxRadius,
        center = center,
    )
    if (baseW > 0.01f) {
        drawCircle(
            color = blockColor.copy(alpha = 0.85f * baseW),
            radius = maxRadius * 0.78f,
            center = center,
        )
    }
}

private fun DrawScope.drawCoreMedallion(
    center: Offset,
    coreRadius: Float,
    ringRadius: Float,
    insetColor: Color,
    blockColor: Color,
    accent: Color,
    weight: Float,
    isDark: Boolean,
) {
    drawCircle(
        color = insetColor.copy(alpha = (if (isDark) 0.72f else 0.82f) * weight),
        radius = coreRadius,
        center = center,
    )
    drawCircle(
        color = blockColor.copy(alpha = 0.55f * weight),
        radius = coreRadius * 0.84f,
        center = center,
    )
    drawCircle(
        color = accent.copy(alpha = 0.14f * weight),
        radius = ringRadius,
        center = center,
        style = Stroke(width = 1.5.dp.toPx()),
    )
}

private fun DrawScope.drawSonarOrRadar(
    center: Offset,
    innerRadius: Float,
    outerRadius: Float,
    accent: Color,
    time: Float,
    weight: Float,
    outward: Boolean,
    reducedMotion: Boolean,
) {
    val strokePx = 1.6.dp.toPx()
    repeat(3) { index ->
        val raw = if (reducedMotion) (index + 1) / 4f else (time * 0.48f + index / 3f) % 1f
        val progress = if (outward) raw else 1f - raw
        val radius = innerRadius + (outerRadius - innerRadius) * progress
        val edgeFade = sin(raw * PI).toFloat().coerceIn(0f, 1f)
        val alpha = edgeFade * 0.34f * weight * if (reducedMotion) 0.5f else 1f
        drawCircle(
            color = accent.copy(alpha = alpha),
            radius = radius,
            center = center,
            style = Stroke(width = strokePx),
        )
    }

    if (!reducedMotion) {
        val sweepStart = if (outward) (time * 78f) % 360f else (360f - (time * 72f) % 360f)
        val arcSize = Size(outerRadius * 2f, outerRadius * 2f)
        drawArc(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.12f * weight), Color.Transparent),
                center = center,
                radius = outerRadius,
            ),
            startAngle = sweepStart,
            sweepAngle = 52f,
            useCenter = true,
            topLeft = Offset(center.x - outerRadius, center.y - outerRadius),
            size = arcSize,
        )
    }
}

private fun DrawScope.drawConnectAndProgressRings(
    center: Offset,
    ringRadius: Float,
    maxRadius: Float,
    trackColor: Color,
    accent: Color,
    connectW: Float,
    progressW: Float,
    progress: Float,
    connectAngle: Float,
    time: Float,
    isSending: Boolean,
    reducedMotion: Boolean,
) {
    val totalW = (connectW + progressW).coerceAtLeast(0.001f)
    val ringW = maxOf(connectW, progressW)
    val strokePx = 6.dp.toPx()
    val arcSize = Size(ringRadius * 2f, ringRadius * 2f)
    val topLeft = Offset(center.x - ringRadius, center.y - ringRadius)

    drawArc(
        color = trackColor.copy(alpha = 0.92f * ringW),
        startAngle = 0f,
        sweepAngle = 360f,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = strokePx, cap = StrokeCap.Round),
    )

    // 握手旋转尾迹弧（权重平滑切换到 PROGRESS 时无缝收敛到 -90°）。
    if (connectW > 0.005f) {
        val tailSweep = 108f
        drawArc(
            color = accent.copy(alpha = 0.24f * connectW),
            startAngle = connectAngle - tailSweep * 0.4f,
            sweepAngle = tailSweep * 0.4f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        drawArc(
            color = accent.copy(alpha = 0.95f * connectW),
            startAngle = connectAngle,
            sweepAngle = tailSweep * 0.65f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        val headRad = Math.toRadians((connectAngle + tailSweep * 0.65f).toDouble())
        val headPoint = Offset(
            center.x + ringRadius * cos(headRad).toFloat(),
            center.y + ringRadius * sin(headRad).toFloat(),
        )
        drawCircle(
            color = accent.copy(alpha = connectW),
            radius = strokePx * 0.72f,
            center = headPoint,
        )
    }

    if (progressW > 0.005f) {
        val connectMix = (connectW / totalW).coerceIn(0f, 1f)
        val startAngle = -90f + shortestAngleDelta(-90f, connectAngle) * connectMix
        val sweep = (progress.coerceIn(0f, 1f) * 360f).coerceAtLeast(if (progress > 0f) 4f else 0f)
        if (sweep > 0.5f) {
            drawArc(
                color = accent.copy(alpha = progressW),
                startAngle = startAngle,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            val tipRad = Math.toRadians((startAngle + sweep).toDouble())
            val tip = Offset(
                center.x + ringRadius * cos(tipRad).toFloat(),
                center.y + ringRadius * sin(tipRad).toFloat(),
            )
            drawCircle(
                color = accent.copy(alpha = 0.28f * progressW),
                radius = strokePx * 1.35f,
                center = tip,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.92f * progressW),
                radius = strokePx * 0.42f,
                center = tip,
            )
        }

        // 定向数据微尘流：发送向外逸散，接收向中心汇聚。
        if (!reducedMotion) {
            val particleCount = 10
            for (i in 0 until particleCount) {
                val baseAngle = (i.toFloat() / particleCount) * TWO_PI + time * (if (isSending) 0.24f else -0.24f)
                val raw = (time * 0.62f + i * 0.17f) % 1f
                val travel = if (isSending) raw else 1f - raw
                val dist = ringRadius + (maxRadius - ringRadius) * (0.14f + 0.86f * travel)
                val fade = sin(raw * PI).toFloat().coerceIn(0f, 1f)
                val dotCenter = Offset(
                    center.x + dist * cos(baseAngle),
                    center.y + dist * sin(baseAngle),
                )
                drawCircle(
                    color = accent.copy(alpha = 0.46f * fade * progressW),
                    radius = (1.6f + 1.4f * (1f - travel)).dp.toPx(),
                    center = dotCenter,
                )
            }
        }
    }
}

private fun DrawScope.drawWarningRing(
    center: Offset,
    ringRadius: Float,
    accent: Color,
    time: Float,
    weight: Float,
    dashEffect: PathEffect,
    reducedMotion: Boolean,
) {
    val pulse = if (reducedMotion) 1f else 0.72f + 0.28f * sin(time * 3.1f)
    drawCircle(
        color = accent.copy(alpha = 0.78f * pulse * weight),
        radius = ringRadius + if (reducedMotion) 0f else (pulse - 0.85f) * 4.dp.toPx(),
        center = center,
        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, pathEffect = dashEffect),
    )
}

private fun DrawScope.drawErrorRing(
    center: Offset,
    ringRadius: Float,
    coreRadius: Float,
    errorColor: Color,
    weight: Float,
) {
    drawCircle(
        color = errorColor.copy(alpha = 0.12f * weight),
        radius = coreRadius,
        center = center,
    )
    drawCircle(
        color = errorColor.copy(alpha = 0.90f * weight),
        radius = ringRadius,
        center = center,
        style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
    )
}

private fun DrawScope.drawSuccessRingAndCheck(
    center: Offset,
    ringRadius: Float,
    maxRadius: Float,
    accent: Color,
    weight: Float,
    trim: Float,
    burst: Float,
    checkPath: Path,
    trimPath: Path,
    pathMeasure: PathMeasure,
) {
    val ringScale = 1f + sin(burst.coerceIn(0f, 1f) * PI).toFloat() * 0.06f
    drawCircle(
        color = accent.copy(alpha = 0.14f * weight),
        radius = ringRadius * 0.86f * ringScale,
        center = center,
    )
    drawCircle(
        color = accent.copy(alpha = weight),
        radius = ringRadius * ringScale,
        center = center,
        style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round),
    )

    // 单次放射微粒与扩散细环，仅在进入 SUCCESS 时播放一次不循环。
    if (burst in 0.01f..0.99f) {
        val fade = (1f - burst).coerceIn(0f, 1f)
        drawCircle(
            color = accent.copy(alpha = 0.36f * fade * weight),
            radius = ringRadius + (maxRadius - ringRadius) * burst,
            center = center,
            style = Stroke(width = 1.6.dp.toPx()),
        )
        repeat(8) { index ->
            val angle = index * (TWO_PI / 8f) - (PI / 2.0).toFloat()
            val dist = ringRadius + (maxRadius - ringRadius) * (0.12f + 0.88f * burst)
            drawCircle(
                color = accent.copy(alpha = 0.65f * fade * weight),
                radius = (2.8f * fade + 1.2f).dp.toPx(),
                center = Offset(
                    center.x + dist * cos(angle),
                    center.y + dist * sin(angle),
                ),
            )
        }
    }

    // 复用 Path 与 PathMeasure，一笔勾勒中心对勾，避免每帧分配对象。
    val r = ringRadius * 0.42f
    checkPath.reset()
    checkPath.moveTo(center.x - r * 0.78f, center.y + r * 0.04f)
    checkPath.lineTo(center.x - r * 0.18f, center.y + r * 0.62f)
    checkPath.lineTo(center.x + r * 0.84f, center.y - r * 0.56f)

    pathMeasure.setPath(checkPath, forceClosed = false)
    trimPath.reset()
    pathMeasure.getSegment(
        startDistance = 0f,
        stopDistance = pathMeasure.length * trim.coerceIn(0f, 1f),
        destination = trimPath,
        startWithMoveTo = true,
    )
    drawPath(
        path = trimPath,
        color = accent.copy(alpha = weight),
        style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}

private fun DrawScope.drawNfcDualPhones(
    center: Offset,
    accent: Color,
    amberAccent: Color,
    phoneFill: Color,
    phoneSurface: Color,
    onSurface: Color,
    time: Float,
    weight: Float,
    waitW: Float,
    interruptW: Float,
    gapFactor: Float,
    dashEffect: PathEffect,
    reducedMotion: Boolean,
) {
    val phoneW = 36.dp.toPx()
    val phoneH = 66.dp.toPx()
    val breathePx = if (reducedMotion || waitW <= 0.01f) 0f else sin(time * 2.8f) * 3.5.dp.toPx() * waitW
    val halfGap = (32.dp.toPx() * gapFactor) + breathePx
    val phoneTint = if (interruptW > 0.35f) amberAccent else accent

    // 双机背面之间的感应波弧（等待态）或琥珀重贴虚线（中断态）。
    if (waitW > 0.01f) {
        repeat(2) { index ->
            val cycle = if (reducedMotion) (index + 1) * 0.33f else (time * 0.8f + index * 0.5f) % 1f
            val r = 10.dp.toPx() + 22.dp.toPx() * cycle
            val alpha = (1f - cycle) * 0.52f * waitW * weight
            drawArc(
                color = accent.copy(alpha = alpha),
                startAngle = -50f,
                sweepAngle = 100f,
                useCenter = false,
                topLeft = Offset(center.x - r, center.y - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = accent.copy(alpha = alpha),
                startAngle = 130f,
                sweepAngle = 100f,
                useCenter = false,
                topLeft = Offset(center.x - r, center.y - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }

    if (interruptW > 0.01f) {
        val gapStart = center.x - halfGap + phoneW / 2f + 4.dp.toPx()
        val gapEnd = center.x + halfGap - phoneW / 2f - 4.dp.toPx()
        if (gapEnd > gapStart) {
            drawLine(
                color = amberAccent.copy(alpha = 0.85f * interruptW * weight),
                start = Offset(gapStart, center.y),
                end = Offset(gapEnd, center.y),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = dashEffect,
            )
        }
    }

    // 左侧手机轮廓
    drawPhoneSilhouette(
        topLeft = Offset(center.x - halfGap - phoneW / 2f, center.y - phoneH / 2f),
        phoneSize = Size(phoneW, phoneH),
        fill = phoneFill.copy(alpha = 0.92f * weight),
        innerScreen = phoneSurface.copy(alpha = 0.85f * weight),
        outline = phoneTint.copy(alpha = 0.72f * weight),
        speaker = onSurface.copy(alpha = 0.30f * weight),
    )

    // 右侧手机轮廓
    drawPhoneSilhouette(
        topLeft = Offset(center.x + halfGap - phoneW / 2f, center.y - phoneH / 2f),
        phoneSize = Size(phoneW, phoneH),
        fill = phoneFill.copy(alpha = 0.92f * weight),
        innerScreen = phoneSurface.copy(alpha = 0.85f * weight),
        outline = phoneTint.copy(alpha = 0.72f * weight),
        speaker = onSurface.copy(alpha = 0.30f * weight),
    )
}

private fun DrawScope.drawPhoneSilhouette(
    topLeft: Offset,
    phoneSize: Size,
    fill: Color,
    innerScreen: Color,
    outline: Color,
    speaker: Color,
) {
    val outerCorner = CornerRadius(10.dp.toPx(), 10.dp.toPx())
    val inset = 3.dp.toPx()
    drawRoundRect(
        color = fill,
        topLeft = topLeft,
        size = phoneSize,
        cornerRadius = outerCorner,
    )
    drawRoundRect(
        color = innerScreen,
        topLeft = Offset(topLeft.x + inset, topLeft.y + inset),
        size = Size(phoneSize.width - inset * 2f, phoneSize.height - inset * 2f),
        cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
    )
    drawRoundRect(
        color = outline,
        topLeft = topLeft,
        size = phoneSize,
        cornerRadius = outerCorner,
        style = Stroke(width = 2.dp.toPx()),
    )
    drawLine(
        color = speaker,
        start = Offset(topLeft.x + phoneSize.width * 0.36f, topLeft.y + 8.dp.toPx()),
        end = Offset(topLeft.x + phoneSize.width * 0.64f, topLeft.y + 8.dp.toPx()),
        strokeWidth = 2.dp.toPx(),
        cap = StrokeCap.Round,
    )
}

@Composable
private fun rememberTransferAccentColor(tone: TransferTone): Color {
    val scheme = MaterialTheme.colorScheme
    return when (tone) {
        TransferTone.PRIMARY -> scheme.primary
        TransferTone.TEAL -> dawnGlyphColors(DawnGlyphTone.Teal).contentColor
        TransferTone.AMBER -> dawnGlyphColors(DawnGlyphTone.Amber).contentColor
        TransferTone.ERROR -> scheme.error
    }
}

private fun TransferTone.toGlyphTone(): DawnGlyphTone = when (this) {
    TransferTone.PRIMARY -> DawnGlyphTone.Primary
    TransferTone.TEAL -> DawnGlyphTone.Teal
    TransferTone.AMBER -> DawnGlyphTone.Amber
    TransferTone.ERROR -> DawnGlyphTone.Danger
}

private fun TransferHeroGlyph.toIcon(): ImageVector = when (this) {
    TransferHeroGlyph.WIFI -> Icons.Rounded.Wifi
    TransferHeroGlyph.BLUETOOTH -> Icons.Rounded.Bluetooth
    TransferHeroGlyph.NFC -> Icons.Rounded.Nfc
    TransferHeroGlyph.QR -> Icons.Rounded.QrCode2
    TransferHeroGlyph.SHIELD -> Icons.Rounded.Shield
    TransferHeroGlyph.LOCK -> Icons.Rounded.Lock
    TransferHeroGlyph.ERROR -> Icons.Rounded.ErrorOutline
    TransferHeroGlyph.CHECK -> Icons.Rounded.Check
}

private fun wrapAngle360(deg: Float): Float {
    val mod = deg % 360f
    return if (mod < 0f) mod + 360f else mod
}

private fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float {
    var diff = (toDeg - fromDeg) % 360f
    if (diff > 180f) diff -= 360f
    if (diff < -180f) diff += 360f
    return diff
}
