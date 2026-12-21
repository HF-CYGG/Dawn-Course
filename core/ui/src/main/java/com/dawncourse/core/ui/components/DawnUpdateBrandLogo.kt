package com.dawncourse.core.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnUpdatePalette
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnUpdatePalette
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.flow.first

/**
 * 破晓品牌图标的运行状态，驱动「方案 A · 破晓晶框 · 彗星流光」的连续物理编排。
 *
 * 状态切换时保留既有位置与速度，支持中途反向打断而不发生硬切。
 */
enum class DawnBrandLogoMode {
    /** 静谧稳态，暂停物理循环以降低耗电。 */
    IDLE,
    /** 入场聚拢：从 `0.88` 体积沿对角线错峰弹簧归位并伴随扫光。 */
    ENTER,
    /** 检查更新中：边框彗星流光顺时针巡航，外圈色块如琴键般轻浮。 */
    CHECKING,
    /** 已是最新：光束从实时角度加速因果闭合为翠绿晶框并外扩消散。 */
    UP_TO_DATE,
    /** 发现新版本：底层呈现克制的蓝金破晓柔光，暖色块低幅呼吸。 */
    AVAILABLE,
    /** 下载中：晶透边框作为充能进度光轨，九宫格沿对角顺序点亮。 */
    DOWNLOADING,
    /** 校验中：九宫格向心聚焦微脉动，边框双彗星对向巡检。 */
    VERIFYING,
    /** 就绪待安装：全体弹性盛放并常驻柔和翠绿同心光框。 */
    READY,
    /** 刚完成更新：三幕破晓新生（蓄光微压 → 十字 90° 钟表微旋与光谱环 → 暖金扫光归零）。 */
    JUST_UPDATED,
}

// NOTE: 设计坐标系固定为 72x72。外框向内微缩 0.75 以确保 1.45 折光描边不被画布裁剪，
// 此时内边距为 6.0 - 0.75 = 5.25，外角 14.45 - 5.25 = 9.20，与四角外色块保持严格同心。
private const val DESIGN_SIZE = 72f
private const val FRAME_HALF = 36f
private const val FRAME_INSET = 0.75f
private const val FRAME_RADIUS = 14.45f
private const val TILE_ORIGIN = 6.0f
private const val TILE_SIZE = 17.6f
private const val TILE_HALF = TILE_SIZE * 0.5f
private const val TILE_GAP = 3.6f
private const val TILE_PITCH = TILE_SIZE + TILE_GAP
private const val TILE_OUTER_RADIUS = 9.2f
private const val TILE_INNER_RADIUS = 3.8f
private const val TILE_COUNT = 9

// 与 DawnMotionTokens.playfulSpring() 精确对齐：k = 380, ζ = 0.85 -> c = 2 * ζ * sqrt(k) ≈ 33.14f
private const val SPRING_STIFFNESS = 380f
private const val SPRING_DAMPING = 33.1f
private const val MAX_SUBSTEP_SEC = 0.008f
private const val MAX_FRAME_DT_SEC = 0.05f
private const val MAX_TILT_DEG = 4.5f

private val CROSS_TILE_INDICES = intArrayOf(1, 3, 4, 5, 7)
private val CORNER_TILE_INDICES = intArrayOf(0, 2, 6, 8)
private val WARM_TILE_INDICES = intArrayOf(5, 7, 8)

private val DARK_TILES = arrayOf(
    Color(0xFF374054), Color(0xFF3D72F4), Color(0xFFEDF2F9),
    Color(0xFF5BC0EE), Color(0xFFFFFFFF), Color(0xFFF4C33C),
    Color(0xFFEDF2F9), Color(0xFFEE6E32), Color(0xFFE23D36),
)

private val LIGHT_TILES = arrayOf(
    Color(0xFF252B38), Color(0xFF3367EB), Color(0xFFE8EEF7),
    Color(0xFF4CB4E6), Color(0xFFFFFFFF), Color(0xFFF0BC2E),
    Color(0xFFE8EEF7), Color(0xFFE86629), Color(0xFFDC362F),
)

private val DAWN_SPECTRUM_COLORS = listOf(
    Color(0xFF3367EB),
    Color(0xFF4CB4E6),
    Color(0xFFF0BC2E),
    Color(0xFFE86629),
    Color(0xFFDC362F),
    Color(0xFF3367EB),
)

/**
 * 绘制 Dawn 破晓动态品牌图标（方案 A · 破晓晶框 · 彗星流光）。
 *
 * 物理推进完全位于 `withFrameNanos` 中并以 `FloatArray` 承接状态，空闲收敛后自动休眠，
 * 绘制阶段通过读取帧计数器避免触发组合重组。当系统开启减弱动画时，仅静态表达当前语义色框与进度。
 *
 * @param mode 当前动画状态，默认为 [DawnBrandLogoMode.IDLE]。
 * @param downloadProgress 下载进度，取值 `[0f, 1f]`；为 `null` 时使用柔和巡航脉动兜底。
 * @param visualSize 图标主体的目标绘制尺寸；为 `null` 时占满父容器短边，指定更小值可为外扩光环留白。
 * @param interactive 是否启用按压微沉、3D 微倾与松手物理涟漪反馈。
 * @param showBadge 是否在右下角绘制带底色描边的语义角标。
 * @param onCelebrationPeak [DawnBrandLogoMode.JUST_UPDATED] 第二幕（约 `250ms`）爆发时刻回调一次。
 */
@Composable
fun DawnUpdateBrandLogo(
    modifier: Modifier = Modifier,
    mode: DawnBrandLogoMode = DawnBrandLogoMode.IDLE,
    downloadProgress: Float? = null,
    visualSize: Dp? = null,
    interactive: Boolean = false,
    showBadge: Boolean = false,
    onCelebrationPeak: (() -> Unit)? = null,
) {
    val palette = rememberDawnUpdatePalette()
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val reducedMotion = LocalReducedMotion.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    val latestOnPeak by rememberUpdatedState(onCelebrationPeak)
    val latestMode by rememberUpdatedState(mode)
    val latestProgress by rememberUpdatedState(downloadProgress)

    val state = remember { LogoPhysicsState() }
    val cache = remember { LogoDrawCache() }

    LaunchedEffect(mode, downloadProgress, reducedMotion) {
        state.applyMode(
            newMode = mode,
            downloadProgress = downloadProgress,
            reducedMotion = reducedMotion,
        )
    }

    // 物理主循环：仅在存在活跃动效或未收敛弹簧时申请帧回调，稳态时挂起等待唤醒信号。
    LaunchedEffect(state, reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        while (true) {
            if (!state.needsFrame(latestMode, latestProgress)) {
                snapshotFlow { state.wakeToken }.first { state.needsFrame(latestMode, latestProgress) }
            }
            var lastNanos = 0L
            while (state.needsFrame(latestMode, latestProgress)) {
                withFrameNanos { nanos ->
                    if (lastNanos == 0L) {
                        lastNanos = nanos
                        return@withFrameNanos
                    }
                    val rawDt = (nanos - lastNanos) * 1e-9f
                    lastNanos = nanos
                    val dt = rawDt.coerceIn(0f, MAX_FRAME_DT_SEC)
                    if (dt <= 0f) return@withFrameNanos

                    val events = state.step(
                        dt = dt,
                        mode = latestMode,
                        downloadProgress = latestProgress,
                    )
                    if (events and EVENT_PEAK != 0) {
                        latestOnPeak?.invoke()
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    if (events and EVENT_CONFIRM != 0) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    }
                    state.frameTick++
                }
            }
        }
    }

    val interactionModifier = if (interactive && !reducedMotion) {
        Modifier.pointerInput(state, haptic) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                state.onPressUpdate(
                    x = down.position.x,
                    y = down.position.y,
                    width = size.width.toFloat(),
                    height = size.height.toFloat(),
                )
                var released = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        released = !change.isConsumed
                        state.onPressRelease(
                            x = change.position.x,
                            y = change.position.y,
                            width = size.width.toFloat(),
                            height = size.height.toFloat(),
                            emitRipple = released,
                        )
                        if (released) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        break
                    }
                    state.onPressUpdate(
                        x = change.position.x,
                        y = change.position.y,
                        width = size.width.toFloat(),
                        height = size.height.toFloat(),
                    )
                }
                if (!released && state.isPressed) {
                    state.onPressCancel()
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(interactionModifier)
            .graphicsLayer {
                if (reducedMotion) {
                    scaleX = 1f
                    scaleY = 1f
                    rotationX = 0f
                    rotationY = 0f
                } else {
                    // 读取 frameTick 以确保仅在图层更新阶段响应物理帧，不触发重组。
                    state.frameTick
                    val combinedScale = state.chassisScale * state.pressScale
                    scaleX = combinedScale
                    scaleY = combinedScale
                    rotationX = state.tiltX
                    rotationY = state.tiltY
                    cameraDistance = 12f * density
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val canvasMin = min(size.width, size.height)
            if (canvasMin <= 0f) return@Canvas
            val targetPx = visualSize?.toPx()?.coerceAtMost(canvasMin) ?: canvasMin
            val scaleFactor = targetPx / DESIGN_SIZE
            val originX = (size.width - targetPx) * 0.5f
            val originY = (size.height - targetPx) * 0.5f

            state.frameTick
            state.iconOriginX = originX
            state.iconOriginY = originY
            state.iconSpan = targetPx

            withTransform({
                translate(left = originX, top = originY)
                scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = Offset.Zero)
            }) {
                drawDawnLogoScene(
                    state = state,
                    cache = cache,
                    palette = palette,
                    isDark = isDark,
                    mode = mode,
                    downloadProgress = downloadProgress,
                    reducedMotion = reducedMotion,
                    showBadge = showBadge,
                )
            }
        }
    }
}

/**
 * 在画布中自绘的对勾图标，入场时按路径进度从 `0f` 描边到 `1f`。
 *
 * 当系统开启减弱动画或 [animateOnEnter] 为 `false` 时直接完整绘制，避免不必要的入场闪烁。
 *
 * @param tint 对勾描边颜色。
 * @param animateOnEnter 是否在首次进入组合时播放描边入场动效。
 */
@Composable
fun DawnAnimatedCheckIcon(
    tint: Color,
    modifier: Modifier = Modifier,
    animateOnEnter: Boolean = true,
) {
    val reducedMotion = LocalReducedMotion.current
    val shouldAnimate = animateOnEnter && !reducedMotion
    val progress = remember { Animatable(if (shouldAnimate) 0f else 1f) }
    val drawCache = remember { CheckIconPathCache() }

    LaunchedEffect(shouldAnimate) {
        if (shouldAnimate) {
            progress.snapTo(0f)
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = 320,
                    easing = DawnMotionTokens.EaseOutStrong,
                ),
            )
        } else {
            progress.snapTo(1f)
        }
    }

    Canvas(modifier = modifier) {
        val fraction = progress.value.coerceIn(0f, 1f)
        if (fraction <= 0f) return@Canvas
        drawCache.ensureSize(size.width, size.height)
        drawCache.segmentPath.reset()
        drawCache.measure.getSegment(
            startDistance = 0f,
            stopDistance = drawCache.measure.length * fraction,
            destination = drawCache.segmentPath,
            startWithMoveTo = true,
        )
        drawPath(
            path = drawCache.segmentPath,
            color = tint,
            style = Stroke(
                width = size.minDimension * 0.14f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
    }
}

private const val EVENT_PEAK = 1
private const val EVENT_CONFIRM = 2

private class LogoPhysicsState {
    var frameTick by mutableIntStateOf(0)
    var wakeToken by mutableIntStateOf(0)

    private var currentMode: DawnBrandLogoMode = DawnBrandLogoMode.IDLE
    private var modeTime: Float = 0f
    private var sweepActive: Boolean = false
    var sweepProgress: Float = 1.5f
    var sweepWarm: Boolean = false

    // 供交互点击与涟漪映射使用的实际绘制区域（仅主线程读写）。
    var iconOriginX: Float = 0f
    var iconOriginY: Float = 0f
    var iconSpan: Float = 0f

    var chassisScale: Float = 1f
    private var chassisScaleV: Float = 0f
    private var chassisScaleTarget: Float = 1f

    var pressScale: Float = 1f
    private var pressScaleV: Float = 0f
    private var pressScaleTarget: Float = 1f

    var tiltX: Float = 0f
    private var tiltXV: Float = 0f
    private var tiltXTarget: Float = 0f

    var tiltY: Float = 0f
    private var tiltYV: Float = 0f
    private var tiltYTarget: Float = 0f

    var isPressed: Boolean = false

    val tileScale = FloatArray(TILE_COUNT) { 1f }
    private val tileScaleV = FloatArray(TILE_COUNT)
    private val tileScaleTarget = FloatArray(TILE_COUNT) { 1f }

    val tileYOffset = FloatArray(TILE_COUNT)
    private val tileYV = FloatArray(TILE_COUNT)
    private val tileYTarget = FloatArray(TILE_COUNT)

    val tileAlpha = FloatArray(TILE_COUNT) { 1f }
    private val tileAlphaV = FloatArray(TILE_COUNT)
    private val tileAlphaTarget = FloatArray(TILE_COUNT) { 1f }

    val tileGlow = FloatArray(TILE_COUNT)
    private val tileGlowV = FloatArray(TILE_COUNT)
    private val tileGlowTarget = FloatArray(TILE_COUNT)

    val tileRot = FloatArray(TILE_COUNT)
    private val tileRotV = FloatArray(TILE_COUNT)
    private val tileRotTarget = FloatArray(TILE_COUNT)

    private val rippleDelay = FloatArray(TILE_COUNT) { -1f }
    private val ripplePower = FloatArray(TILE_COUNT)

    var beamHead: Float = 0f
    var beamArc: Float = 0f
    var beamAlpha: Float = 0f
    var beamSecondAlpha: Float = 0f
    var beamGreenMix: Float = 0f
    var beamCloseActive: Boolean = false
    private var beamCloseElapsed: Float = 0f
    private var beamCloseStartArc: Float = 0.24f

    var okRingAlpha: Float = 0f
    var haloProgress: Float = 0f
    var haloAlpha: Float = 0f
    var haloSpectrum: Boolean = false

    var ambientGlow: Float = 0f
    private var ambientGlowTarget: Float = 0f
    var dawnPhase: Float = 0f

    var progressSmooth: Float = 0f
    private var progressSmoothV: Float = 0f
    private var lastDownloadLitCount: Int = 0

    private var peakFired: Boolean = false
    private var confirmFired: Boolean = false
    private var enterSweepFired: Boolean = false
    private var reducedApplied: Boolean = false
    private var initialized: Boolean = false

    fun applyMode(
        newMode: DawnBrandLogoMode,
        downloadProgress: Float?,
        reducedMotion: Boolean,
    ) {
        if (reducedMotion) {
            reducedApplied = true
            currentMode = newMode
            snapToRestForReducedMotion(newMode, downloadProgress)
            frameTick++
            return
        }

        if (reducedApplied) {
            reducedApplied = false
            resetTransientState()
        }

        if (initialized && newMode == currentMode) {
            if (newMode == DawnBrandLogoMode.DOWNLOADING) {
                wake()
            }
            return
        }

        val previousMode = currentMode
        initialized = true
        currentMode = newMode
        modeTime = 0f
        peakFired = false
        confirmFired = false
        enterSweepFired = false

        when (newMode) {
            DawnBrandLogoMode.IDLE -> {
                chassisScaleTarget = 1f
                ambientGlowTarget = 0f
                beamCloseActive = false
                for (i in 0 until TILE_COUNT) {
                    tileScaleTarget[i] = 1f
                    tileYTarget[i] = 0f
                    tileAlphaTarget[i] = 1f
                    tileGlowTarget[i] = 0f
                    tileRotTarget[i] = 0f
                }
            }

            DawnBrandLogoMode.ENTER -> {
                chassisScale = 0.88f
                chassisScaleV = 0f
                chassisScaleTarget = 1f
                ambientGlowTarget = 0f
                beamCloseActive = false
                for (i in 0 until TILE_COUNT) {
                    tileScale[i] = 0.82f
                    tileScaleV[i] = 0f
                    tileScaleTarget[i] = 1f
                    tileAlpha[i] = 0.45f
                    tileAlphaV[i] = 0f
                    tileAlphaTarget[i] = 1f
                    tileYTarget[i] = 0f
                    tileGlowTarget[i] = 0f
                    tileRot[i] = 0f
                    tileRotTarget[i] = 0f
                }
            }

            DawnBrandLogoMode.CHECKING -> {
                chassisScaleTarget = 1f
                ambientGlowTarget = 0f
                beamCloseActive = false
                if (beamAlpha < 0.05f) {
                    beamArc = 0.28f
                }
                for (i in 0 until TILE_COUNT) {
                    tileScaleTarget[i] = 1f
                    tileAlphaTarget[i] = 1f
                    tileGlowTarget[i] = 0f
                }
            }

            DawnBrandLogoMode.UP_TO_DATE -> {
                chassisScaleTarget = 1f
                ambientGlowTarget = 0f
                // NOTE: 继承光束实时位置 beamHead 并加速拉长闭合，避免切换瞬间的角度跳变。
                beamCloseActive = true
                beamCloseElapsed = 0f
                beamCloseStartArc = if (previousMode == DawnBrandLogoMode.CHECKING || beamAlpha > 0.1f) {
                    beamArc.coerceIn(0.18f, 0.85f)
                } else {
                    0.22f
                }
                beamAlpha = 1f
                beamSecondAlpha = 0f
                for (i in 0 until TILE_COUNT) {
                    tileYTarget[i] = 0f
                    tileAlphaTarget[i] = 1f
                }
            }

            DawnBrandLogoMode.AVAILABLE -> {
                chassisScaleTarget = 1f
                ambientGlowTarget = 0.65f
                beamCloseActive = false
                for (i in 0 until TILE_COUNT) {
                    tileScaleTarget[i] = 1f
                    tileAlphaTarget[i] = 1f
                    tileGlowTarget[i] = 0f
                }
            }

            DawnBrandLogoMode.DOWNLOADING -> {
                chassisScaleTarget = 1f
                ambientGlowTarget = 0.20f
                beamCloseActive = false
                val target = downloadProgress?.coerceIn(0f, 1f) ?: 0f
                if (previousMode != DawnBrandLogoMode.DOWNLOADING) {
                    progressSmooth = target
                    progressSmoothV = 0f
                    lastDownloadLitCount = 0
                }
                for (i in 0 until TILE_COUNT) {
                    tileYTarget[i] = 0f
                    tileGlowTarget[i] = 0f
                }
            }

            DawnBrandLogoMode.VERIFYING -> {
                chassisScaleTarget = 1f
                ambientGlowTarget = 0.28f
                beamCloseActive = false
                for (i in 0 until TILE_COUNT) {
                    tileAlphaTarget[i] = 1f
                    tileYTarget[i] = 0f
                }
            }

            DawnBrandLogoMode.READY -> {
                chassisScaleTarget = 1f
                ambientGlowTarget = 0.24f
                beamCloseActive = false
                beamGreenMix = 1f
                haloSpectrum = false
                haloProgress = 0f
                haloAlpha = 0.88f
                chassisScaleV += 1.4f
                for (i in 0 until TILE_COUNT) {
                    tileScale[i] = (tileScale[i] * 0.94f).coerceAtMost(0.97f)
                    tileScaleV[i] += 1.6f
                    tileScaleTarget[i] = 1f
                    tileYTarget[i] = 0f
                    tileAlphaTarget[i] = 1f
                    tileGlowTarget[i] = 0f
                }
                triggerSweep()
            }

            DawnBrandLogoMode.JUST_UPDATED -> {
                // 阶段 1（0..250ms）：向心蓄光微压。
                chassisScaleTarget = 0.91f
                ambientGlowTarget = 0.62f
                beamCloseActive = false
                for (i in 0 until TILE_COUNT) {
                    tileScaleTarget[i] = 0.86f
                    tileYTarget[i] = 0f
                    tileAlphaTarget[i] = 1f
                    tileGlowTarget[i] = 0.45f
                    tileRot[i] = 0f
                    tileRotV[i] = 0f
                    tileRotTarget[i] = 0f
                }
            }
        }
        wake()
    }

    fun onPressUpdate(x: Float, y: Float, width: Float, height: Float) {
        if (width <= 0f || height <= 0f) return
        val nx = ((x / width) * 2f - 1f).coerceIn(-1f, 1f)
        val ny = ((y / height) * 2f - 1f).coerceIn(-1f, 1f)
        isPressed = true
        pressScaleTarget = 0.96f
        tiltYTarget = nx * MAX_TILT_DEG
        tiltXTarget = -ny * MAX_TILT_DEG
        wake()
    }

    fun onPressRelease(x: Float, y: Float, width: Float, height: Float, emitRipple: Boolean) {
        isPressed = false
        pressScaleTarget = 1f
        tiltXTarget = 0f
        tiltYTarget = 0f
        if (emitRipple && width > 0f && height > 0f) {
            val left = if (iconSpan > 0f) iconOriginX else 0f
            val top = if (iconSpan > 0f) iconOriginY else 0f
            val spanW = if (iconSpan > 0f) iconSpan else width
            val spanH = if (iconSpan > 0f) iconSpan else height
            val col = (((x - left) / spanW) * 3f).toInt().coerceIn(0, 2)
            val row = (((y - top) / spanH) * 3f).toInt().coerceIn(0, 2)
            for (r in 0 until 3) {
                for (c in 0 until 3) {
                    val idx = r * 3 + c
                    val dist = hypot((c - col).toFloat(), (r - row).toFloat())
                    rippleDelay[idx] = dist * 0.032f
                    ripplePower[idx] = (1f - dist * 0.24f).coerceAtLeast(0.38f)
                }
            }
        }
        wake()
    }

    fun onPressCancel() {
        isPressed = false
        pressScaleTarget = 1f
        tiltXTarget = 0f
        tiltYTarget = 0f
        wake()
    }

    fun wake() {
        wakeToken++
    }

    fun needsFrame(mode: DawnBrandLogoMode, downloadProgress: Float?): Boolean {
        if (isPressed || sweepActive || beamCloseActive || haloAlpha > 0.01f) return true
        when (mode) {
            DawnBrandLogoMode.CHECKING,
            DawnBrandLogoMode.AVAILABLE,
            DawnBrandLogoMode.VERIFYING,
            -> return true

            DawnBrandLogoMode.DOWNLOADING -> {
                if (downloadProgress == null) return true
                if (abs(downloadProgress.coerceIn(0f, 1f) - progressSmooth) > 0.002f) return true
                if (abs(progressSmoothV) > 0.01f) return true
            }

            DawnBrandLogoMode.ENTER -> if (modeTime < 0.55f) return true
            DawnBrandLogoMode.UP_TO_DATE -> if (modeTime < 1.15f) return true
            DawnBrandLogoMode.READY -> if (modeTime < 0.72f) return true
            DawnBrandLogoMode.JUST_UPDATED -> if (modeTime < 1.25f) return true
            DawnBrandLogoMode.IDLE -> Unit
        }
        for (i in 0 until TILE_COUNT) {
            if (rippleDelay[i] >= 0f) return true
        }
        if (abs(chassisScale - chassisScaleTarget) > 0.001f || abs(chassisScaleV) > 0.008f) return true
        if (abs(pressScale - pressScaleTarget) > 0.001f || abs(pressScaleV) > 0.008f) return true
        if (abs(tiltX - tiltXTarget) > 0.01f || abs(tiltXV) > 0.05f) return true
        if (abs(tiltY - tiltYTarget) > 0.01f || abs(tiltYV) > 0.05f) return true
        if (abs(ambientGlow - ambientGlowTarget) > 0.008f) return true
        if (beamAlpha > 0.01f && mode != DawnBrandLogoMode.CHECKING && mode != DawnBrandLogoMode.VERIFYING) return true
        if (beamSecondAlpha > 0.01f && mode != DawnBrandLogoMode.VERIFYING) return true
        for (i in 0 until TILE_COUNT) {
            if (abs(tileScale[i] - tileScaleTarget[i]) > 0.001f || abs(tileScaleV[i]) > 0.008f) return true
            if (abs(tileYOffset[i] - tileYTarget[i]) > 0.02f || abs(tileYV[i]) > 0.08f) return true
            if (abs(tileAlpha[i] - tileAlphaTarget[i]) > 0.005f || abs(tileAlphaV[i]) > 0.02f) return true
            if (abs(tileGlow[i] - tileGlowTarget[i]) > 0.005f || abs(tileGlowV[i]) > 0.02f) return true
            if (abs(tileRot[i] - tileRotTarget[i]) > 0.05f || abs(tileRotV[i]) > 0.2f) return true
        }
        return false
    }

    fun step(
        dt: Float,
        mode: DawnBrandLogoMode,
        downloadProgress: Float?,
    ): Int {
        var events = 0
        modeTime += dt
        dawnPhase += dt

        // 更新离散阶段事件与连续目标值。
        events = events or updateChoreography(dt, mode, downloadProgress)

        // 更新手势涟漪倒计时。
        for (i in 0 until TILE_COUNT) {
            val d = rippleDelay[i]
            if (d >= 0f) {
                val next = d - dt
                if (next <= 0f) {
                    rippleDelay[i] = -1f
                    val p = ripplePower[i]
                    tileScaleV[i] += 2.35f * p
                    tileYV[i] -= 18f * p
                    tileGlow[i] = (tileGlow[i] + 0.55f * p).coerceAtMost(1f)
                } else {
                    rippleDelay[i] = next
                }
            }
        }

        // 以 <= 8ms 的固定子步推进二阶弹簧，保障 60Hz/120Hz/掉帧下物理一致且稳定。
        var remaining = dt
        while (remaining > 0f) {
            val sub = min(remaining, MAX_SUBSTEP_SEC)
            remaining -= sub
            integrateSprings(sub)
        }

        // 结束阶段 3 时将已旋转 90° 的十字方格模 90° 归零，视觉完全一致且零回转。
        if (mode == DawnBrandLogoMode.JUST_UPDATED && modeTime >= 1.22f) {
            var crossSettled = true
            for (idx in CROSS_TILE_INDICES) {
                if (abs(tileRot[idx] - 90f) > 0.35f || abs(tileRotV[idx]) > 1.5f) {
                    crossSettled = false
                    break
                }
            }
            if (crossSettled) {
                for (idx in CROSS_TILE_INDICES) {
                    tileRot[idx] = 0f
                    tileRotV[idx] = 0f
                    tileRotTarget[idx] = 0f
                }
            }
        }

        return events
    }

    private fun updateChoreography(
        dt: Float,
        mode: DawnBrandLogoMode,
        downloadProgress: Float?,
    ): Int {
        var events = 0

        if (sweepActive) {
            sweepProgress += dt * 2.55f
            if (sweepProgress > 1.45f) {
                sweepActive = false
            }
        }

        if (haloAlpha > 0f) {
            val haloSpeed = if (haloSpectrum) 1.55f else 1.75f
            haloProgress = (haloProgress + dt * haloSpeed).coerceAtMost(1f)
            haloAlpha = (haloAlpha - dt * (if (haloSpectrum) 1.25f else 1.5f)).coerceAtLeast(0f)
        }

        ambientGlow += (ambientGlowTarget - ambientGlow) * (dt * 6f).coerceAtMost(1f)

        when (mode) {
            DawnBrandLogoMode.IDLE -> {
                beamAlpha = (beamAlpha - dt * 4f).coerceAtLeast(0f)
                beamSecondAlpha = (beamSecondAlpha - dt * 4f).coerceAtLeast(0f)
                beamGreenMix = (beamGreenMix - dt * 3f).coerceAtLeast(0f)
                okRingAlpha = (okRingAlpha - dt * 3f).coerceAtLeast(0f)
            }

            DawnBrandLogoMode.ENTER -> {
                beamAlpha = (beamAlpha - dt * 4f).coerceAtLeast(0f)
                beamSecondAlpha = (beamSecondAlpha - dt * 4f).coerceAtLeast(0f)
                okRingAlpha = (okRingAlpha - dt * 3f).coerceAtLeast(0f)
                // 对角线 22ms 紧凑错峰归位（最大延迟 4 * 0.022 = 88ms）。
                for (r in 0 until 3) {
                    for (c in 0 until 3) {
                        val idx = r * 3 + c
                        val delay = (r + c) * 0.022f
                        if (modeTime >= delay) {
                            tileScaleTarget[idx] = 1f
                            tileAlphaTarget[idx] = 1f
                        } else {
                            tileScaleTarget[idx] = 0.82f
                            tileAlphaTarget[idx] = 0.45f
                        }
                    }
                }
                if (!enterSweepFired && modeTime >= 0.19f) {
                    enterSweepFired = true
                    triggerSweep()
                }
            }

            DawnBrandLogoMode.CHECKING -> {
                beamHead = (beamHead + dt * 0.78f) % 1f
                beamArc += (0.28f - beamArc) * (dt * 6f).coerceAtMost(1f)
                beamAlpha = (beamAlpha + dt * 4.5f).coerceAtMost(1f)
                beamSecondAlpha = (beamSecondAlpha - dt * 5f).coerceAtLeast(0f)
                beamGreenMix = (beamGreenMix - dt * 4f).coerceAtLeast(0f)
                okRingAlpha = (okRingAlpha - dt * 3.5f).coerceAtLeast(0f)
                // 外圈 8 格按顺时针相位如琴键般起伏，中心白格轻呼吸。
                val perimeterOrder = intArrayOf(0, 1, 2, 5, 8, 7, 6, 3)
                for (stepIdx in perimeterOrder.indices) {
                    val tileIdx = perimeterOrder[stepIdx]
                    val phase = dawnPhase * 4.4f - stepIdx * 0.62f
                    val wave = (sin(phase) * 0.5f + 0.5f)
                    tileYTarget[tileIdx] = -wave * 1.45f
                    tileScaleTarget[tileIdx] = 1f + wave * 0.028f
                    tileGlowTarget[tileIdx] = wave * 0.35f
                }
                val centerPulse = sin(dawnPhase * 3.2f)
                tileYTarget[4] = 0f
                tileScaleTarget[4] = 1f + centerPulse * 0.024f
                tileGlowTarget[4] = (centerPulse * 0.5f + 0.5f) * 0.25f
            }

            DawnBrandLogoMode.UP_TO_DATE -> {
                beamSecondAlpha = (beamSecondAlpha - dt * 6f).coerceAtLeast(0f)
                if (beamCloseActive) {
                    beamCloseElapsed += dt
                    val t = (beamCloseElapsed / 0.40f).coerceIn(0f, 1f)
                    val eased = 1f - (1f - t) * (1f - t) * (1f - t)
                    beamHead = (beamHead + dt * (0.85f + 0.7f * (1f - t))) % 1f
                    beamArc = beamCloseStartArc + (1f - beamCloseStartArc) * eased
                    beamGreenMix = (beamGreenMix + dt * 4.5f).coerceAtMost(1f)
                    if (t >= 1f) {
                        beamCloseActive = false
                    }
                } else {
                    beamArc = 1f
                    beamGreenMix = 1f
                    beamAlpha = (beamAlpha - dt * 1.85f).coerceAtLeast(0f)
                }
                okRingAlpha += (0.28f - okRingAlpha) * (dt * 4f).coerceAtMost(1f)
                if (!confirmFired && modeTime >= 0.34f) {
                    confirmFired = true
                    events = events or EVENT_CONFIRM
                    haloSpectrum = false
                    haloProgress = 0f
                    haloAlpha = 0.85f
                    triggerSweep()
                    // 中心向外轻涟漪。
                    for (r in 0 until 3) {
                        for (c in 0 until 3) {
                            val idx = r * 3 + c
                            val dist = hypot((c - 1).toFloat(), (r - 1).toFloat())
                            rippleDelay[idx] = dist * 0.045f
                            ripplePower[idx] = (0.72f - dist * 0.16f).coerceAtLeast(0.32f)
                        }
                    }
                }
            }

            DawnBrandLogoMode.AVAILABLE -> {
                beamAlpha = (beamAlpha - dt * 3.5f).coerceAtLeast(0f)
                beamSecondAlpha = (beamSecondAlpha - dt * 4f).coerceAtLeast(0f)
                okRingAlpha = (okRingAlpha - dt * 3f).coerceAtLeast(0f)
                ambientGlowTarget = 0.58f + sin(dawnPhase * 2.1f) * 0.14f
                for (i in 0 until TILE_COUNT) {
                    tileYTarget[i] = 0f
                    tileScaleTarget[i] = 1f
                    tileGlowTarget[i] = 0f
                }
                // 暖色块（金、橙、红）执行低幅悬浮呼吸，引导视线。
                for (k in WARM_TILE_INDICES.indices) {
                    val idx = WARM_TILE_INDICES[k]
                    val breath = sin(dawnPhase * 2.8f + k * 0.7f) * 0.5f + 0.5f
                    tileYTarget[idx] = -breath * 1.1f
                    tileScaleTarget[idx] = 1f + breath * 0.025f
                    tileGlowTarget[idx] = breath * 0.28f
                }
            }

            DawnBrandLogoMode.DOWNLOADING -> {
                okRingAlpha = (okRingAlpha - dt * 3f).coerceAtLeast(0f)
                beamGreenMix = (beamGreenMix - dt * 4f).coerceAtLeast(0f)
                beamSecondAlpha = (beamSecondAlpha - dt * 5f).coerceAtLeast(0f)
                if (downloadProgress == null) {
                    beamHead = (beamHead + dt * 0.62f) % 1f
                    beamArc += (0.28f - beamArc) * (dt * 6f).coerceAtMost(1f)
                    beamAlpha = (beamAlpha + dt * 4f).coerceAtMost(0.92f)
                    for (r in 0 until 3) {
                        for (c in 0 until 3) {
                            val idx = r * 3 + c
                            val diag = (r + c) * 0.48f
                            val wave = sin(dawnPhase * 3.8f - diag) * 0.5f + 0.5f
                            tileAlphaTarget[idx] = 0.55f + wave * 0.45f
                            tileScaleTarget[idx] = 0.96f + wave * 0.05f
                        }
                    }
                } else {
                    beamAlpha = (beamAlpha - dt * 5f).coerceAtLeast(0f)
                    val clamped = downloadProgress.coerceIn(0f, 1f)
                    val litCount = (clamped * TILE_COUNT).toInt().coerceIn(0, TILE_COUNT)
                    if (litCount > lastDownloadLitCount) {
                        for (i in lastDownloadLitCount until litCount) {
                            val idx = DIAGONAL_ORDER[i]
                            tileScaleV[idx] += 1.9f
                        }
                        lastDownloadLitCount = litCount
                    } else if (litCount < lastDownloadLitCount) {
                        lastDownloadLitCount = litCount
                    }
                    for (orderIdx in DIAGONAL_ORDER.indices) {
                        val tileIdx = DIAGONAL_ORDER[orderIdx]
                        val threshold = orderIdx / TILE_COUNT.toFloat()
                        val localLit = ((clamped - threshold) * TILE_COUNT).coerceIn(0f, 1f)
                        tileAlphaTarget[tileIdx] = 0.36f + localLit * 0.64f
                        tileScaleTarget[tileIdx] = 0.94f + localLit * 0.06f
                    }
                }
            }

            DawnBrandLogoMode.VERIFYING -> {
                okRingAlpha = (okRingAlpha - dt * 3f).coerceAtLeast(0f)
                beamHead = (beamHead + dt * 0.88f) % 1f
                beamArc += (0.22f - beamArc) * (dt * 6f).coerceAtMost(1f)
                beamAlpha = (beamAlpha + dt * 4.5f).coerceAtMost(1f)
                beamSecondAlpha = (beamSecondAlpha + dt * 4.5f).coerceAtMost(1f)
                beamGreenMix = (beamGreenMix - dt * 3f).coerceAtLeast(0f)
                // 九宫格向心聚焦微脉动。
                for (r in 0 until 3) {
                    for (c in 0 until 3) {
                        val idx = r * 3 + c
                        val dist = hypot((c - 1).toFloat(), (r - 1).toFloat())
                        val pulse = sin(dawnPhase * 5.2f + dist * 0.85f) * 0.5f + 0.5f
                        tileScaleTarget[idx] = 0.95f + pulse * 0.07f
                        tileGlowTarget[idx] = pulse * 0.32f
                    }
                }
            }

            DawnBrandLogoMode.READY -> {
                beamAlpha = (beamAlpha - dt * 3.5f).coerceAtLeast(0f)
                beamSecondAlpha = (beamSecondAlpha - dt * 4f).coerceAtLeast(0f)
                okRingAlpha += (0.72f - okRingAlpha) * (dt * 5f).coerceAtMost(1f)
                if (!confirmFired && modeTime >= 0.08f) {
                    confirmFired = true
                    events = events or EVENT_CONFIRM
                }
            }

            DawnBrandLogoMode.JUST_UPDATED -> {
                beamAlpha = (beamAlpha - dt * 4f).coerceAtLeast(0f)
                beamSecondAlpha = (beamSecondAlpha - dt * 4f).coerceAtLeast(0f)
                okRingAlpha = (okRingAlpha - dt * 2.5f).coerceAtLeast(0f)

                if (modeTime >= 0.25f && !peakFired) {
                    // 阶段 2（250ms）：回调峰值、爆发光谱光环、十字 5 格执行 90° 钟表微旋。
                    peakFired = true
                    events = events or EVENT_PEAK
                    chassisScaleTarget = 1f
                    chassisScaleV += 1.85f
                    haloSpectrum = true
                    haloProgress = 0f
                    haloAlpha = 0.96f
                    for (idx in CROSS_TILE_INDICES) {
                        tileRotTarget[idx] = 90f
                        tileScaleTarget[idx] = 1f
                        tileGlowTarget[idx] = 0.25f
                    }
                    for (idx in CORNER_TILE_INDICES) {
                        tileScaleTarget[idx] = 1f
                        tileScaleV[idx] += 1.65f
                        tileGlowTarget[idx] = 0.20f
                    }
                }

                if (modeTime >= 0.56f && !confirmFired) {
                    // 阶段 3（560ms）：确认触感与 45° 暖金扫光，回归静谧稳态。
                    confirmFired = true
                    events = events or EVENT_CONFIRM
                    ambientGlowTarget = 0f
                    triggerSweep(warm = true)
                    for (i in 0 until TILE_COUNT) {
                        tileGlowTarget[i] = 0f
                    }
                }
            }
        }

        // 平滑下载进度值。
        if (mode == DawnBrandLogoMode.DOWNLOADING && downloadProgress != null) {
            val target = downloadProgress.coerceIn(0f, 1f)
            val force = (target - progressSmooth) * 160f - progressSmoothV * 24f
            progressSmoothV += force * dt
            progressSmooth = (progressSmooth + progressSmoothV * dt).coerceIn(0f, 1f)
        }

        return events
    }

    private fun integrateSprings(dt: Float) {
        // 底盘缩放与 3D 微倾。
        val cForce = (chassisScaleTarget - chassisScale) * SPRING_STIFFNESS - chassisScaleV * SPRING_DAMPING
        chassisScaleV += cForce * dt
        chassisScale += chassisScaleV * dt

        val pForce = (pressScaleTarget - pressScale) * 440f - pressScaleV * 34f
        pressScaleV += pForce * dt
        pressScale += pressScaleV * dt

        val txForce = (tiltXTarget - tiltX) * 320f - tiltXV * 28f
        tiltXV += txForce * dt
        tiltX += tiltXV * dt

        val tyForce = (tiltYTarget - tiltY) * 320f - tiltYV * 28f
        tiltYV += tyForce * dt
        tiltY += tiltYV * dt

        for (i in 0 until TILE_COUNT) {
            val sForce = (tileScaleTarget[i] - tileScale[i]) * SPRING_STIFFNESS - tileScaleV[i] * SPRING_DAMPING
            tileScaleV[i] += sForce * dt
            tileScale[i] += tileScaleV[i] * dt

            val yForce = (tileYTarget[i] - tileYOffset[i]) * SPRING_STIFFNESS - tileYV[i] * SPRING_DAMPING
            tileYV[i] += yForce * dt
            tileYOffset[i] += tileYV[i] * dt

            val aForce = (tileAlphaTarget[i] - tileAlpha[i]) * 260f - tileAlphaV[i] * 30f
            tileAlphaV[i] += aForce * dt
            tileAlpha[i] = (tileAlpha[i] + tileAlphaV[i] * dt).coerceIn(0.15f, 1f)

            val gForce = (tileGlowTarget[i] - tileGlow[i]) * 220f - tileGlowV[i] * 26f
            tileGlowV[i] += gForce * dt
            tileGlow[i] = (tileGlow[i] + tileGlowV[i] * dt).coerceIn(0f, 1f)

            val rForce = (tileRotTarget[i] - tileRot[i]) * 380f - tileRotV[i] * 34f
            tileRotV[i] += rForce * dt
            tileRot[i] += tileRotV[i] * dt
        }
    }

    private fun triggerSweep(warm: Boolean = false) {
        sweepActive = true
        sweepWarm = warm
        sweepProgress = -0.35f
    }

    private fun resetTransientState() {
        chassisScale = 1f
        chassisScaleV = 0f
        pressScale = 1f
        pressScaleV = 0f
        tiltX = 0f
        tiltXV = 0f
        tiltY = 0f
        tiltYV = 0f
        isPressed = false
        sweepActive = false
        sweepWarm = false
        sweepProgress = 1.5f
        haloAlpha = 0f
        haloProgress = 0f
        beamCloseActive = false
        beamAlpha = 0f
        beamSecondAlpha = 0f
        for (i in 0 until TILE_COUNT) {
            tileScale[i] = 1f
            tileScaleV[i] = 0f
            tileYOffset[i] = 0f
            tileYV[i] = 0f
            tileAlpha[i] = 1f
            tileAlphaV[i] = 0f
            tileGlow[i] = 0f
            tileGlowV[i] = 0f
            tileRot[i] = 0f
            tileRotV[i] = 0f
            tileRotTarget[i] = 0f
            rippleDelay[i] = -1f
        }
    }

    private fun snapToRestForReducedMotion(
        mode: DawnBrandLogoMode,
        downloadProgress: Float?,
    ) {
        resetTransientState()
        okRingAlpha = when (mode) {
            DawnBrandLogoMode.READY -> 0.78f
            DawnBrandLogoMode.UP_TO_DATE -> 0.35f
            else -> 0f
        }
        ambientGlow = if (mode == DawnBrandLogoMode.AVAILABLE) 0.42f else 0f
        ambientGlowTarget = ambientGlow
        if (mode == DawnBrandLogoMode.DOWNLOADING && downloadProgress != null) {
            val clamped = downloadProgress.coerceIn(0f, 1f)
            progressSmooth = clamped
            for (orderIdx in DIAGONAL_ORDER.indices) {
                val tileIdx = DIAGONAL_ORDER[orderIdx]
                val threshold = orderIdx / TILE_COUNT.toFloat()
                val localLit = ((clamped - threshold) * TILE_COUNT).coerceIn(0f, 1f)
                tileAlpha[tileIdx] = 0.36f + localLit * 0.64f
            }
        }
    }

    companion object {
        // 对角线顺序：用于 DOWNLOADING 时从左上向右下逐格点亮。
        private val DIAGONAL_ORDER = intArrayOf(0, 1, 3, 2, 4, 6, 5, 7, 8)
    }
}

/** 预分配路径、测量器与静态渐变画刷，避免绘制帧内产生临时对象。 */
private class LogoDrawCache {
    val framePath = Path()
    val frameMeasure = PathMeasure()
    val beamSegPath = Path()
    val haloPath = Path()
    val localTilePaths: Array<Path> = Array(TILE_COUNT) { idx ->
        val row = idx / 3
        val col = idx % 3
        val tl = if (row == 0 && col == 0) TILE_OUTER_RADIUS else TILE_INNER_RADIUS
        val tr = if (row == 0 && col == 2) TILE_OUTER_RADIUS else TILE_INNER_RADIUS
        val br = if (row == 2 && col == 2) TILE_OUTER_RADIUS else TILE_INNER_RADIUS
        val bl = if (row == 2 && col == 0) TILE_OUTER_RADIUS else TILE_INNER_RADIUS
        buildRoundedRectPath(
            left = -TILE_HALF,
            top = -TILE_HALF,
            right = TILE_HALF,
            bottom = TILE_HALF,
            tl = tl,
            tr = tr,
            br = br,
            bl = bl,
        )
    }

    val darkFaceBrush = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.055f),
        1f to Color(0xFFF4C33C).copy(alpha = 0.024f),
        startY = FRAME_INSET,
        endY = DESIGN_SIZE - FRAME_INSET,
    )

    val lightFaceBrush = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.72f),
        1f to Color(0xFFE8F0FC).copy(alpha = 0.55f),
        startY = FRAME_INSET,
        endY = DESIGN_SIZE - FRAME_INSET,
    )

    val refractionRimBrush = Brush.linearGradient(
        0f to Color.White.copy(alpha = 0.86f),
        0.48f to Color.White.copy(alpha = 0.16f),
        1f to Color(0xFFF0BC2E).copy(alpha = 0.34f),
        start = Offset(FRAME_INSET, FRAME_INSET),
        end = Offset(DESIGN_SIZE - FRAME_INSET, DESIGN_SIZE - FRAME_INSET),
    )

    val spectrumBrush = Brush.sweepGradient(
        colors = DAWN_SPECTRUM_COLORS,
        center = Offset(FRAME_HALF, FRAME_HALF),
    )

    val tileGlossDark = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.18f),
        0.58f to Color.Transparent,
        startY = -TILE_HALF,
        endY = TILE_HALF,
    )

    val tileGlossLight = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.24f),
        0.58f to Color.Transparent,
        startY = -TILE_HALF,
        endY = TILE_HALF,
    )

    val tileGlossWhite = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.34f),
        0.48f to Color.Transparent,
        startY = -TILE_HALF,
        endY = TILE_HALF,
    )

    val badgeArrowPath = Path().apply {
        moveTo(0f, 3.2f)
        lineTo(0f, -3.1f)
        moveTo(-2.7f, -0.4f)
        lineTo(0f, -3.2f)
        lineTo(2.7f, -0.4f)
    }

    val badgeCheckPath = Path().apply {
        moveTo(-3.1f, 0.2f)
        lineTo(-0.8f, 2.5f)
        lineTo(3.2f, -2.2f)
    }

    init {
        val left = FRAME_INSET
        val top = FRAME_INSET
        val right = DESIGN_SIZE - FRAME_INSET
        val bottom = DESIGN_SIZE - FRAME_INSET
        val r = FRAME_RADIUS
        // 从顶部中点顺时针构建闭合轮廓，使 PathMeasure 归一化参数 0 位于 12 点钟方向。
        framePath.moveTo(FRAME_HALF, top)
        framePath.lineTo(right - r, top)
        framePath.arcTo(Rect(right - 2f * r, top, right, top + 2f * r), -90f, 90f, false)
        framePath.lineTo(right, bottom - r)
        framePath.arcTo(Rect(right - 2f * r, bottom - 2f * r, right, bottom), 0f, 90f, false)
        framePath.lineTo(left + r, bottom)
        framePath.arcTo(Rect(left, bottom - 2f * r, left + 2f * r, bottom), 90f, 90f, false)
        framePath.lineTo(left, top + r)
        framePath.arcTo(Rect(left, top, left + 2f * r, top + 2f * r), 180f, 90f, false)
        framePath.lineTo(FRAME_HALF, top)
        frameMeasure.setPath(framePath, forceClosed = false)
    }
}

private class CheckIconPathCache {
    private var lastW = -1f
    private var lastH = -1f
    val fullPath = Path()
    val segmentPath = Path()
    val measure = PathMeasure()

    fun ensureSize(width: Float, height: Float) {
        if (width == lastW && height == lastH) return
        lastW = width
        lastH = height
        fullPath.reset()
        fullPath.moveTo(width * 0.22f, height * 0.52f)
        fullPath.lineTo(width * 0.42f, height * 0.72f)
        fullPath.lineTo(width * 0.79f, height * 0.30f)
        measure.setPath(fullPath, forceClosed = false)
    }
}

private fun buildRoundedRectPath(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    tl: Float,
    tr: Float,
    br: Float,
    bl: Float,
): Path = Path().apply {
    moveTo(left + tl, top)
    lineTo(right - tr, top)
    arcTo(Rect(right - 2f * tr, top, right, top + 2f * tr), -90f, 90f, false)
    lineTo(right, bottom - br)
    arcTo(Rect(right - 2f * br, bottom - 2f * br, right, bottom), 0f, 90f, false)
    lineTo(left + bl, bottom)
    arcTo(Rect(left, bottom - 2f * bl, left + 2f * bl, bottom), 90f, 90f, false)
    lineTo(left, top + tl)
    arcTo(Rect(left, top, left + 2f * tl, top + 2f * tl), 180f, 90f, false)
    close()
}

private fun DrawScope.drawDawnLogoScene(
    state: LogoPhysicsState,
    cache: LogoDrawCache,
    palette: DawnUpdatePalette,
    isDark: Boolean,
    mode: DawnBrandLogoMode,
    downloadProgress: Float?,
    reducedMotion: Boolean,
    showBadge: Boolean,
) {
    // 1. 底层克制破晓柔光（AVAILABLE / JUST_UPDATED 等状态）。
    if (state.ambientGlow > 0.01f) {
        val alphaScale = state.ambientGlow
        drawCircle(
            brush = Brush.radialGradient(
                0f to Color(0xFF3D72F4).copy(alpha = (if (isDark) 0.30f else 0.16f) * alphaScale),
                1f to Color.Transparent,
                center = Offset(22f, 24f),
                radius = 40f,
            ),
            radius = 40f,
            center = Offset(22f, 24f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                0f to Color(0xFFF0BC2E).copy(alpha = (if (isDark) 0.24f else 0.16f) * alphaScale),
                1f to Color.Transparent,
                center = Offset(52f, 50f),
                radius = 38f,
            ),
            radius = 38f,
            center = Offset(52f, 50f),
        )
    }

    // 2. 浅色模式下极淡柔和底投影。
    if (!isDark) {
        drawRoundRect(
            color = Color(0xFF111827).copy(alpha = 0.045f),
            topLeft = Offset(FRAME_INSET, FRAME_INSET + 1.8f),
            size = Size(DESIGN_SIZE - FRAME_INSET * 2f, DESIGN_SIZE - FRAME_INSET * 2f),
            cornerRadius = CornerRadius(FRAME_RADIUS, FRAME_RADIUS),
        )
    }

    // 3. 晶透折光外框内面与三层精致描边（定形细边 + 折光边 + 内倒角微边）。
    val frameSide = DESIGN_SIZE - FRAME_INSET * 2f
    drawPath(
        path = cache.framePath,
        brush = if (isDark) cache.darkFaceBrush else cache.lightFaceBrush,
    )
    drawPath(
        path = cache.framePath,
        color = if (isDark) Color.White.copy(alpha = 0.11f) else Color(0xFF111827).copy(alpha = 0.11f),
        style = Stroke(width = 1.25f),
    )
    drawPath(
        path = cache.framePath,
        brush = cache.refractionRimBrush,
        style = Stroke(width = 1.45f),
    )
    drawRoundRect(
        color = Color.White.copy(alpha = if (isDark) 0.12f else 0.42f),
        topLeft = Offset(FRAME_INSET + 1.1f, FRAME_INSET + 1.1f),
        size = Size(frameSide - 2.2f, frameSide - 2.2f),
        cornerRadius = CornerRadius(FRAME_RADIUS - 1.1f, FRAME_RADIUS - 1.1f),
        style = Stroke(width = 0.75f),
    )

    // 4. 翠绿语义同心光框（UP_TO_DATE 温和常驻 / READY 清晰常驻）。
    if (state.okRingAlpha > 0.01f) {
        drawPath(
            path = cache.framePath,
            color = palette.ok.copy(alpha = state.okRingAlpha * 0.24f),
            style = Stroke(width = 4.2f),
        )
        drawPath(
            path = cache.framePath,
            color = palette.ok.copy(alpha = state.okRingAlpha * 0.88f),
            style = Stroke(width = 1.55f),
        )
    }

    // 5. 下载进度充能光轨（具象进度时从顶部顺时针充能，带白热光头）。
    if (mode == DawnBrandLogoMode.DOWNLOADING && downloadProgress != null) {
        val trackColor = if (isDark) Color.White.copy(alpha = 0.12f) else Color(0xFF111827).copy(alpha = 0.08f)
        drawPath(
            path = cache.framePath,
            color = trackColor,
            style = Stroke(width = 1.6f),
        )
        val frac = state.progressSmooth.coerceIn(0f, 1f)
        if (frac > 0.005f) {
            drawPerimeterSegment(
                cache = cache,
                startFrac = 0f,
                endFrac = frac,
                color = palette.accent.copy(alpha = 0.28f),
                strokeWidth = 4.4f,
            )
            drawPerimeterSegment(
                cache = cache,
                startFrac = 0f,
                endFrac = frac,
                color = palette.accent,
                strokeWidth = 1.85f,
            )
            if (!reducedMotion) {
                val headDist = (cache.frameMeasure.length * frac).coerceIn(0f, cache.frameMeasure.length)
                val headPos = cache.frameMeasure.getPosition(headDist)
                if (headPos.isSpecified) {
                    drawCircle(
                        color = palette.accent.copy(alpha = 0.42f),
                        radius = 3.2f,
                        center = headPos,
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 1.45f,
                        center = headPos,
                    )
                }
            }
        }
    }

    // 6. 彗星拖尾 Border Beam（CHECKING 单彗星 / UP_TO_DATE 因果闭合 / VERIFYING 双彗星）。
    if (!reducedMotion && state.beamAlpha > 0.01f && state.beamArc > 0.01f) {
        val beamColor = lerp(palette.accent, palette.ok, state.beamGreenMix.coerceIn(0f, 1f))
        drawCometBeam(
            cache = cache,
            headFrac = state.beamHead,
            arcFrac = state.beamArc,
            color = beamColor,
            alpha = state.beamAlpha,
            drawHeadBead = !state.beamCloseActive && state.beamArc < 0.92f,
        )
    }
    if (!reducedMotion && state.beamSecondAlpha > 0.01f) {
        drawCometBeam(
            cache = cache,
            headFrac = (state.beamHead + 0.5f) % 1f,
            arcFrac = 0.20f,
            color = palette.ok,
            alpha = state.beamSecondAlpha,
            drawHeadBead = true,
        )
    }

    // 7. 外扩同心光环（UP_TO_DATE 翠绿扩散 / JUST_UPDATED 全光谱破晓扩散）。
    if (!reducedMotion && state.haloAlpha > 0.01f) {
        val expand = 1f + state.haloProgress * 0.24f
        val inset = FRAME_INSET
        val baseSide = DESIGN_SIZE - inset * 2f
        val expandedSide = baseSide * expand
        val offset = (DESIGN_SIZE - expandedSide) * 0.5f
        val expandedRadius = FRAME_RADIUS * expand
        val strokeW = (2.6f * (1f - state.haloProgress * 0.55f)).coerceAtLeast(0.8f)

        cache.haloPath.reset()
        cache.haloPath.moveTo(offset + expandedRadius, offset)
        cache.haloPath.lineTo(offset + expandedSide - expandedRadius, offset)
        cache.haloPath.arcTo(
            Rect(offset + expandedSide - 2f * expandedRadius, offset, offset + expandedSide, offset + 2f * expandedRadius),
            -90f, 90f, false,
        )
        cache.haloPath.lineTo(offset + expandedSide, offset + expandedSide - expandedRadius)
        cache.haloPath.arcTo(
            Rect(
                offset + expandedSide - 2f * expandedRadius,
                offset + expandedSide - 2f * expandedRadius,
                offset + expandedSide,
                offset + expandedSide,
            ),
            0f, 90f, false,
        )
        cache.haloPath.lineTo(offset + expandedRadius, offset + expandedSide)
        cache.haloPath.arcTo(
            Rect(offset, offset + expandedSide - 2f * expandedRadius, offset + 2f * expandedRadius, offset + expandedSide),
            90f, 90f, false,
        )
        cache.haloPath.lineTo(offset, offset + expandedRadius)
        cache.haloPath.arcTo(
            Rect(offset, offset, offset + 2f * expandedRadius, offset + 2f * expandedRadius),
            180f, 90f, false,
        )
        cache.haloPath.close()

        if (state.haloSpectrum) {
            drawPath(
                path = cache.haloPath,
                brush = cache.spectrumBrush,
                alpha = state.haloAlpha * 0.85f,
                style = Stroke(width = strokeW * 1.15f),
            )
        } else {
            drawPath(
                path = cache.haloPath,
                color = palette.ok.copy(alpha = state.haloAlpha * 0.72f),
                style = Stroke(width = strokeW),
            )
        }
    }

    // 8. 3x3 同心烤漆九宫格（带着色微影、顶部光泽、轻边与逐格裁切 45° 镜面扫光）。
    val tiles = if (isDark) DARK_TILES else LIGHT_TILES
    val sweepBand = if (!reducedMotion && state.sweepProgress in -0.35f..1.40f) state.sweepProgress else Float.NaN

    for (idx in 0 until TILE_COUNT) {
        val row = idx / 3
        val col = idx % 3
        val baseColor = tiles[idx]
        val tilePath = cache.localTilePaths[idx]
        val cx = TILE_ORIGIN + col * TILE_PITCH + TILE_HALF
        val cy = TILE_ORIGIN + row * TILE_PITCH + TILE_HALF + state.tileYOffset[idx]
        val s = state.tileScale[idx]
        val rot = state.tileRot[idx]
        val alpha = state.tileAlpha[idx]
        val glow = state.tileGlow[idx]

        withTransform({
            translate(left = cx, top = cy)
            if (rot != 0f) rotate(degrees = rot, pivot = Offset.Zero)
            if (s != 1f) scale(scaleX = s, scaleY = s, pivot = Offset.Zero)
        }) {
            val isWhiteTile = idx == 4
            val isPaleTile = idx == 2 || idx == 6

            // 着色投影：浅色采用色相微影，深色采用紧致暗影。
            val shadowColor = when {
                isDark -> Color.Black.copy(alpha = 0.34f * alpha)
                isWhiteTile -> Color(0xFF111827).copy(alpha = 0.09f * alpha)
                isPaleTile -> Color(0xFF111827).copy(alpha = 0.11f * alpha)
                else -> baseColor.copy(alpha = 0.22f * alpha)
            }
            val shadowDy = if (isDark) 1.0f else 1.35f
            withTransform({ translate(left = 0f, top = shadowDy) }) {
                drawPath(path = tilePath, color = shadowColor)
            }

            // 主色块填充。
            drawPath(path = tilePath, color = baseColor.copy(alpha = alpha))

            // 顶部微光泽渐变。
            val glossBrush = when {
                isWhiteTile -> cache.tileGlossWhite
                isDark -> cache.tileGlossDark
                else -> cache.tileGlossLight
            }
            drawPath(path = tilePath, brush = glossBrush, alpha = alpha)

            // 动效高光叠层。
            if (glow > 0.02f) {
                drawPath(
                    path = tilePath,
                    color = Color.White.copy(alpha = (if (isWhiteTile) 0.22f else 0.18f) * glow * alpha),
                )
            }

            // 逐格裁切 45° 镜面扫光（刚完成更新的第三幕切换为暖金高光）。
            if (!sweepBand.isNaN()) {
                val diagNorm = (col + row) * 0.25f
                val delta = sweepBand - diagNorm
                if (delta in -0.34f..0.34f) {
                    val shift = (delta / 0.34f) * (TILE_SIZE * 1.15f)
                    val sweepTint = if (state.sweepWarm) Color(0xFFFFE59A) else Color.White
                    clipPath(tilePath) {
                        drawRect(
                            brush = Brush.linearGradient(
                                0f to Color.Transparent,
                                0.5f to sweepTint.copy(alpha = if (isDark) 0.54f else 0.64f),
                                1f to Color.Transparent,
                                start = Offset(shift - 8.5f, -TILE_HALF - 4f),
                                end = Offset(shift + 8.5f, TILE_HALF + 4f),
                            ),
                            topLeft = Offset(-TILE_HALF, -TILE_HALF),
                            size = Size(TILE_SIZE, TILE_SIZE),
                        )
                    }
                }
            }

            // 顶边细高光与浅色白块极淡描边以保证明度清晰度。
            if (!isDark && (isWhiteTile || isPaleTile)) {
                drawPath(
                    path = tilePath,
                    color = Color(0xFF111827).copy(alpha = (if (isWhiteTile) 0.11f else 0.09f) * alpha),
                    style = Stroke(width = 0.65f),
                )
            } else {
                drawPath(
                    path = tilePath,
                    color = Color.White.copy(alpha = (if (isDark) 0.12f else 0.16f) * alpha),
                    style = Stroke(width = 0.55f),
                )
            }
        }
    }

    // 9. 右下角语义角标（READY 为翠绿底 + 对勾，其他状态为强调色底 + 向上箭头）。
    if (showBadge) {
        val badgeCenter = Offset(61.5f, 61.5f)
        val badgeRadius = 9.0f
        val isReady = mode == DawnBrandLogoMode.READY
        val badgeFill = if (isReady) palette.ok else palette.accent
        val cutoutColor = palette.surfaceL1
        val iconColor = if (isReady) Color.White else palette.accentOn

        drawCircle(
            color = cutoutColor,
            radius = badgeRadius + 2.1f,
            center = badgeCenter,
        )
        drawCircle(
            color = badgeFill,
            radius = badgeRadius,
            center = badgeCenter,
        )
        withTransform({ translate(left = badgeCenter.x, top = badgeCenter.y) }) {
            drawPath(
                path = if (isReady) cache.badgeCheckPath else cache.badgeArrowPath,
                color = iconColor,
                style = Stroke(
                    width = 1.85f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

private fun DrawScope.drawCometBeam(
    cache: LogoDrawCache,
    headFrac: Float,
    arcFrac: Float,
    color: Color,
    alpha: Float,
    drawHeadBead: Boolean,
) {
    val totalLen = cache.frameMeasure.length
    if (totalLen <= 0f) return
    val clampedArc = arcFrac.coerceIn(0f, 1f)
    val startFrac = headFrac - clampedArc

    // 外层柔和辉光拖尾。
    val glowSteps = 6
    for (i in 0 until glowSteps) {
        val t0 = i.toFloat() / glowSteps
        val t1 = (i + 1).toFloat() / glowSteps
        val segAlpha = alpha * 0.24f * (t1 * t1)
        if (segAlpha > 0.005f) {
            drawPerimeterSegment(
                cache = cache,
                startFrac = startFrac + clampedArc * t0,
                endFrac = startFrac + clampedArc * t1,
                color = color.copy(alpha = segAlpha),
                strokeWidth = 4.2f,
            )
        }
    }

    // 主彗星渐隐拖尾（12 段以匹配圆角等弧长衰减，零逐帧对象分配）。
    val steps = 12
    for (i in 0 until steps) {
        val t0 = i.toFloat() / steps
        val t1 = (i + 1).toFloat() / steps
        val tailColor = lerp(color, Color.White, (t1 * t1 * t1) * 0.82f)
        val segAlpha = alpha * (t1 * t1)
        if (segAlpha > 0.005f) {
            drawPerimeterSegment(
                cache = cache,
                startFrac = startFrac + clampedArc * t0,
                endFrac = startFrac + clampedArc * t1,
                color = tailColor.copy(alpha = segAlpha),
                strokeWidth = 1.15f + 0.72f * t1,
            )
        }
    }

    // 彗星白热束首圆点。
    if (drawHeadBead) {
        val normHead = ((headFrac % 1f) + 1f) % 1f
        val headDist = (totalLen * normHead).coerceIn(0f, totalLen)
        val headPos = cache.frameMeasure.getPosition(headDist)
        if (headPos.isSpecified) {
            drawCircle(
                color = color.copy(alpha = alpha * 0.45f),
                radius = 3.6f,
                center = headPos,
            )
            drawCircle(
                color = Color.White.copy(alpha = alpha),
                radius = 1.55f,
                center = headPos,
            )
        }
    }
}

private fun DrawScope.drawPerimeterSegment(
    cache: LogoDrawCache,
    startFrac: Float,
    endFrac: Float,
    color: Color,
    strokeWidth: Float,
) {
    val totalLen = cache.frameMeasure.length
    if (totalLen <= 0f) return
    val span = (endFrac - startFrac).coerceIn(0f, 1f)
    if (span <= 0.0005f) return

    val s = ((startFrac % 1f) + 1f) % 1f
    val e = s + span
    cache.beamSegPath.reset()
    if (e <= 1f) {
        cache.frameMeasure.getSegment(s * totalLen, e * totalLen, cache.beamSegPath, true)
    } else {
        cache.frameMeasure.getSegment(s * totalLen, totalLen, cache.beamSegPath, true)
        cache.frameMeasure.getSegment(0f, (e - 1f) * totalLen, cache.beamSegPath, true)
    }
    drawPath(
        path = cache.beamSegPath,
        color = color,
        style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}
