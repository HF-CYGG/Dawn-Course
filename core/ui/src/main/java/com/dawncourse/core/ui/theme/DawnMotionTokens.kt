package com.dawncourse.core.ui.theme

import androidx.compose.ui.Alignment
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlin.math.roundToInt

/** 根导航根据路由用途选择整屏过渡。 */
enum class DawnPageTransitionType {
    /** 层级页从逻辑末端整幅推入。 */
    SPATIAL_PUSH,

    /** 临时任务页从底部整幅升起。 */
    MODAL_RISE,
}

/**
 * 全局减弱动画状态上下文
 *
 * 当系统关闭动画缩放（Settings.Global.ANIMATOR_DURATION_SCALE == 0f）时为 true。
 * 所有自定义过渡应据此关闭位移与缩放，仅保留短时透明淡入淡出。
 */
val LocalReducedMotion = staticCompositionLocalOf { false }

/**
 * Dawn Course 统一动效设计令牌（Motion Tokens）
 *
 * 汇总跨模块复用的缓动曲线、时长阶梯与弹簧参数，避免各界面散落硬编码动画值。
 */
object DawnMotionTokens {
    /** 强减速曲线：适用于控件反馈、下拉菜单与元素入场，起手利落无拖沓 */
    val EaseOutStrong = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

    /** 抽屉与面板展开曲线：快启长落，适用于二级页切换、面板与卡片展开 */
    val EaseDrawer = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

    /** 屏内平滑移动曲线：适用于分段指示器与同屏元素位移动画 */
    val EaseInOutStrong = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)

    /** 按压微缩反馈时长（毫秒） */
    const val DURATION_PRESS_MS = 120

    /** 轻状态切换与微控件时长（毫秒） */
    const val DURATION_QUICK_MS = 180

    /** 下拉菜单与浮层展开时长（毫秒） */
    const val DURATION_MENU_MS = 220

    /** 菜单退场时长：退场略快于入场以保持利落感（毫秒） */
    const val DURATION_MENU_EXIT_MS = 150

    /** 页内二级页面与步骤切换时长（毫秒） */
    const val DURATION_PAGE_MS = 320

    /** 面板展开与容器变换时长（毫秒） */
    const val DURATION_PANEL_MS = 380

    /** 减弱动画模式下的统一步进淡入淡出时长（毫秒） */
    const val DURATION_REDUCED_MS = 150

    /** 更新画报和诊断抽屉与底页深度联动的时长。 */
    const val DURATION_UPDATE_SHEET_MS = 360

    /** 更新按钮背景从可用、下载到就绪的变形时长。 */
    const val DURATION_UPDATE_CTA_COLOR_MS = 240

    /** 后台更新胶囊的入场和退场共用同一组弹簧参数。 */
    fun <T> updateLivePillSpring(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.82f,
        stiffness = 460f,
    )

    /** 卡片步骤和标签替换的总时长。 */
    const val DURATION_CARD_STEP_MS = 200

    /** 卡片旧内容的淡出时长。 */
    const val DURATION_CARD_EXIT_MS = 70

    /** 卡片新内容在旧内容离场后的起始时刻。 */
    const val DELAY_CARD_ENTER_MS = 90

    /** 默认临界阻尼弹簧：无多余回弹，适合常规位置与尺寸补间 */
    fun <T> snappySpring(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    /** 柔和临界阻尼弹簧：适合面板高度变化与列表重排 */
    fun <T> smoothSpring(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    /** 带轻微物理弹性的弹簧：仅用于有明显手势或切换势能的指示胶囊 */
    fun <T> playfulSpring(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.85f,
        stiffness = 380f,
    )

    /** 设置行尾指示与整个展开块共用的临界阻尼弹簧。 */
    fun <T> unfoldSpring(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 631.65f,
    )

    /** 轻量确认框进场只对内容层缩放。 */
    internal fun <T> dialogEnterSpring(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 522.35f,
    )

    /** 水平方向页内切换规格：前进右侧滑入、返回左侧滑回；减弱动画时退化为短淡入淡出 */
    fun horizontalStepTransform(
        forward: Boolean,
        reducedMotion: Boolean,
    ): ContentTransform {
        if (reducedMotion) {
            return fadeIn(tween(DURATION_REDUCED_MS)) togetherWith fadeOut(tween(DURATION_REDUCED_MS))
        }
        val enterOffset: (Int) -> Int = { fullWidth -> if (forward) fullWidth / 5 else -fullWidth / 5 }
        val exitOffset: (Int) -> Int = { fullWidth -> if (forward) -fullWidth / 8 else fullWidth / 8 }
        val slideSpec: FiniteAnimationSpec<IntOffset> = tween(
            durationMillis = DURATION_PAGE_MS,
            easing = EaseDrawer,
        )
        return (
            slideInHorizontally(animationSpec = slideSpec, initialOffsetX = enterOffset) +
                fadeIn(animationSpec = tween(durationMillis = 220, delayMillis = 50, easing = EaseOutStrong))
            ) togetherWith (
            slideOutHorizontally(animationSpec = slideSpec, targetOffsetX = exitOffset) +
                fadeOut(animationSpec = tween(durationMillis = 130, easing = EaseOutStrong))
            )
    }

    /** 标签切换在卡片内原位错峰换入，尺寸动画由调用方选择单一来源。 */
    fun cardTabTransform(reducedMotion: Boolean): ContentTransform = ContentTransform(
        targetContentEnter = if (reducedMotion) reducedEnter() else cardContentEnter(),
        initialContentExit = if (reducedMotion) reducedExit() else cardContentExit(),
        sizeTransform = null,
    )

    /** 当容器没有其他高度动画时，使用此规格跟随内容尺寸。 */
    /** 无 [com.dawncourse.core.ui.components.DawnUnfold] 的可见性容器默认使用统一高度弹簧。 */
    fun cardExpandEnter(
        reducedMotion: Boolean,
        animationSpec: FiniteAnimationSpec<IntSize>? = null,
    ): EnterTransition =
        if (reducedMotion) reducedEnter()
        else expandVertically(animationSpec ?: unfoldSpring(), expandFrom = Alignment.Top)

    /** 结构折叠和展开沿用同一高度弹簧。 */
    fun cardExpandExit(
        reducedMotion: Boolean,
        animationSpec: FiniteAnimationSpec<IntSize>? = null,
    ): ExitTransition =
        if (reducedMotion) reducedExit()
        else shrinkVertically(animationSpec ?: unfoldSpring(), shrinkTowards = Alignment.Top)

    fun cardSizeSpec(reducedMotion: Boolean): FiniteAnimationSpec<IntSize> =
        if (reducedMotion) snap() else unfoldSpring()

    /** 颜色从当前状态收敛到新目标，减少动效时立即更新。 */
    fun quickColorTween(reducedMotion: Boolean): FiniteAnimationSpec<Color> =
        if (reducedMotion) snap() else pageTween(DURATION_QUICK_MS)

    /** 单选指示图形的轻弹，仅影响局部图形。 */
    fun radioBounceTransform(reducedMotion: Boolean): ContentTransform =
        if (reducedMotion) ContentTransform(EnterTransition.None, ExitTransition.None, sizeTransform = null) else {
            ContentTransform(
                targetContentEnter = scaleIn(playfulSpring(), initialScale = 0.65f) + fadeIn(pageTween(150)),
                initialContentExit = scaleOut(pageTween(110), targetScale = 0.78f) + fadeOut(pageTween(100)),
                sizeTransform = null,
            )
        }

    /** 微状态的透明度反馈使用短缓动，减少动效时直接更新。 */
    fun cardMicroFadeTransform(reducedMotion: Boolean): ContentTransform = ContentTransform(
        targetContentEnter = if (reducedMotion) EnterTransition.None else fadeIn(quickFloatTween(false)),
        initialContentExit = if (reducedMotion) ExitTransition.None else fadeOut(pageTween(120)),
        sizeTransform = null,
    )

    /** 和颜色同步使用的浮点状态补间。 */
    fun quickFloatTween(reducedMotion: Boolean): FiniteAnimationSpec<Float> =
        if (reducedMotion) snap() else pageTween(DURATION_QUICK_MS)

    /** 同步与备份层级推进和贴底抽屉共用的末端缓动。 */
    val EaseSyncDrawer = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** 同步与备份的子页和抽屉过渡时长。 */
    const val DURATION_SYNC_DRAWER_MS = 320

    /** 课表抽屉只在内页过渡时补间正文与动作栏的合计尺寸。 */
    fun courseSheetSizeSpec(reduced: Boolean): FiniteAnimationSpec<IntSize> =
        if (reduced) snap() else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 560f)

    /** 课表抽屉未达关闭阈值时，从实际拖拽位置回到屏幕底边。 */
    internal fun courseSheetReboundSpec(): FiniteAnimationSpec<Float> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 520f)

    /** 同步设置中开关与轻量分段控件共用的微弹弹簧。 */
    fun <T> syncControlSpring(): FiniteAnimationSpec<T> = spring(
        dampingRatio = 0.82f,
        stiffness = 420f,
    )

    /** 浮于页面或抽屉上的主交互使用带回弹的按压弹簧。 */
    internal fun elasticPressSpring(): FiniteAnimationSpec<Float> =
        spring(dampingRatio = 0.593f, stiffness = 311f)

    /** 卡片内容位移占内容宽度的上限。 */
    private const val CARD_STEP_OFFSET_FRACTION = 0.11f

    /** 卡片步骤仅移动内部内容。RTL 调用方将 [forward] 映射为物理方向。 */
    fun cardStepTransform(forward: Boolean, reducedMotion: Boolean): ContentTransform {
        if (reducedMotion) return cardTabTransform(true)
        val direction = if (forward) 1 else -1
        return ContentTransform(
            targetContentEnter = cardContentEnter() + slideInHorizontally(cardContentEnterSpec()) {
                (it * CARD_STEP_OFFSET_FRACTION).toInt() * direction
            },
            initialContentExit = cardContentExit() + slideOutHorizontally(pageTween(DURATION_CARD_EXIT_MS)) {
                -(it * CARD_STEP_OFFSET_FRACTION).toInt() * direction
            },
            sizeTransform = null,
        )
    }

    /** 层级页推入和返回时长。 */
    const val DURATION_PAGE_SNAPPY_MS = 280

    /** 模态任务的进入时长。 */
    const val DURATION_MODAL_ENTER_MS = 300

    /** 模态任务的返回时长。 */
    const val DURATION_MODAL_EXIT_MS = 260

    /** 层级底页水平位移占页面宽度的比例。 */
    const val PAGE_BG_PARALLAX_FRACTION = 0.20f

    /** 层级底页退让后保留的缩放比例。 */
    const val PAGE_BG_SCALE = 0.95f

    /** 层级底页由导航容器绘制的黑色遮罩透明度。 */
    const val PAGE_BG_SCRIM_ALPHA = 0.28f

    /** 模态底页退让后保留的缩放比例。 */
    const val PAGE_MODAL_BG_SCALE = 0.94f

    /** 模态底页由导航容器绘制的黑色遮罩透明度。 */
    const val PAGE_MODAL_BG_SCRIM_ALPHA = 0.34f

    /** 普通层级页保持全不透明，从逻辑末端进入。 */
    fun pagePushEnter(reducedMotion: Boolean, layoutDirection: LayoutDirection): EnterTransition =
        if (reducedMotion) reducedEnter() else slideInHorizontally(pageTween(DURATION_PAGE_SNAPPY_MS)) {
            it * layoutDirection.endDirection
        }

    /** 普通底页向逻辑起点退让。遮罩由持有页面层次的导航容器绘制。 */
    fun pagePushExit(reducedMotion: Boolean, layoutDirection: LayoutDirection): ExitTransition =
        if (reducedMotion) reducedExit() else {
            slideOutHorizontally(pageTween(DURATION_PAGE_SNAPPY_MS)) {
                (-it * PAGE_BG_PARALLAX_FRACTION * layoutDirection.endDirection).roundToInt()
            } + scaleOut(pageTween(DURATION_PAGE_SNAPPY_MS), targetScale = PAGE_BG_SCALE)
        }

    /** 普通底页由退让位置恢复到原始几何。 */
    fun pagePushPopEnter(reducedMotion: Boolean, layoutDirection: LayoutDirection): EnterTransition =
        if (reducedMotion) reducedEnter() else {
            slideInHorizontally(pageTween(DURATION_PAGE_SNAPPY_MS)) {
                (-it * PAGE_BG_PARALLAX_FRACTION * layoutDirection.endDirection).roundToInt()
            } + scaleIn(pageTween(DURATION_PAGE_SNAPPY_MS), initialScale = PAGE_BG_SCALE)
        }

    /** 当前层级页保持全不透明，向逻辑末端退出。 */
    fun pagePushPopExit(reducedMotion: Boolean, layoutDirection: LayoutDirection): ExitTransition =
        if (reducedMotion) reducedExit() else slideOutHorizontally(pageTween(DURATION_PAGE_SNAPPY_MS)) {
            it * layoutDirection.endDirection
        }

    /** 模态任务页保持全不透明，从底部整幅进入。 */
    fun pageModalEnter(reducedMotion: Boolean): EnterTransition =
        if (reducedMotion) reducedEnter() else slideInVertically(pageTween(DURATION_MODAL_ENTER_MS)) { it }

    /** 模态底页在原位缩进，遮罩由导航容器绘制。 */
    fun pageModalExit(reducedMotion: Boolean): ExitTransition =
        if (reducedMotion) reducedExit() else scaleOut(pageTween(DURATION_MODAL_ENTER_MS), targetScale = PAGE_MODAL_BG_SCALE)

    /** 模态底页随任务页关闭恢复原始大小。 */
    fun pageModalPopEnter(reducedMotion: Boolean): EnterTransition =
        if (reducedMotion) reducedEnter() else scaleIn(pageTween(DURATION_MODAL_EXIT_MS), initialScale = PAGE_MODAL_BG_SCALE)

    /** 模态任务页保持全不透明，向底部整幅退出。 */
    fun pageModalPopExit(reducedMotion: Boolean): ExitTransition =
        if (reducedMotion) reducedExit() else slideOutVertically(pageTween(DURATION_MODAL_EXIT_MS)) { it }

    private val LayoutDirection.endDirection: Int
        get() = if (this == LayoutDirection.Ltr) 1 else -1

    private fun <T> pageTween(duration: Int): FiniteAnimationSpec<T> = tween(duration, easing = EaseOutStrong)
    private fun reducedEnter(): EnterTransition = fadeIn(tween(DURATION_REDUCED_MS))
    private fun reducedExit(): ExitTransition = fadeOut(tween(DURATION_REDUCED_MS))
    private fun <T> cardContentEnterSpec(): FiniteAnimationSpec<T> =
        tween(DURATION_CARD_STEP_MS - DELAY_CARD_ENTER_MS, DELAY_CARD_ENTER_MS, EaseOutStrong)

    private fun cardContentEnter(): EnterTransition = fadeIn(cardContentEnterSpec())
    private fun cardContentExit(): ExitTransition = fadeOut(pageTween(DURATION_CARD_EXIT_MS))
}

/**
 * 读取系统动画缩放比例，判断是否启用了减弱动画
 *
 * 异常或非正常 Context 下安全回退为 false，不阻塞首帧组合。
 */
fun Context.isSystemReducedMotionEnabled(): Boolean = runCatching {
    Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

/** 观察系统动画时长缩放，并在宿主恢复时重新读取设置。 */
@Composable
internal fun rememberSystemReducedMotion(): Boolean {
    val context = LocalContext.current
    var reducedMotion by remember(context) { mutableStateOf(context.isSystemReducedMotionEnabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        reducedMotion = context.isSystemReducedMotionEnabled()
    }

    DisposableEffect(context) {
        val resolver = context.contentResolver
        val durationScaleUri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reducedMotion = context.isSystemReducedMotionEnabled()
            }
        }
        // 设备拒绝订阅时仍可在宿主恢复时刷新。注册后补读一次，覆盖首读与注册之间的变化。
        val registered = runCatching {
            resolver.registerContentObserver(durationScaleUri, false, observer)
        }.isSuccess
        reducedMotion = context.isSystemReducedMotionEnabled()
        onDispose {
            if (registered) resolver.unregisterContentObserver(observer)
        }
    }
    return reducedMotion
}

/**
 * 为可点击元素提供按下瞬间的微缩视觉反馈
 *
 * 仅在 GPU 图层阶段执行缩放，不触发布局重组；当系统启用减弱动画或组件禁用时自动跳过。
 *
 * @param interactionSource 绑定到 clickable/Card 的交互源
 * @param enabled 是否启用按压缩放
 * @param pressedScale 按下时的目标缩放比例，默认 0.97f
 */
fun Modifier.pressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
): Modifier = pressScale(
    interactionSource, enabled, pressedScale,
    tween(DawnMotionTokens.DURATION_PRESS_MS, easing = DawnMotionTokens.EaseOutStrong),
)

/** 更新中的小图标仅补间绘制层角度；减弱动态效果时保留静态图标。 */
@Composable
fun Modifier.dawnUpdateSpin(): Modifier {
    if (LocalReducedMotion.current) return this
    val spin = rememberInfiniteTransition(label = "updateStatusSpin")
    val degrees by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(850, easing = LinearEasing)),
        label = "updateStatusDegrees",
    )
    return graphicsLayer { rotationZ = degrees }
}

/** 浮层主交互沿用同一交互源和取消机制，只切换视觉弹簧。 */
fun Modifier.dawnElasticPressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 1.025f,
): Modifier = pressScale(interactionSource, enabled, pressedScale, DawnMotionTokens.elasticPressSpring())

private fun Modifier.pressScale(
    interactionSource: InteractionSource,
    enabled: Boolean,
    pressedScale: Float,
    animationSpec: FiniteAnimationSpec<Float>,
): Modifier = composed {
    if (LocalReducedMotion.current) return@composed Modifier
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed) pressedScale else 1f,
        animationSpec = animationSpec,
        label = "pressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
