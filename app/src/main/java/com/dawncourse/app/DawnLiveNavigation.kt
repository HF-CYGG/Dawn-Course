package com.dawncourse.app

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.unveilIn
import androidx.compose.animation.veilOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import com.dawncourse.core.ui.components.DawnPageInteractionBoundary
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnPageTransitionType
import com.dawncourse.core.ui.theme.LocalReducedMotion

private val LocalLiveNavTopId = compositionLocalOf<String?> { null }

/** 只装饰实时页面。返回手势、取消及提交沿用 NavHost 的同一个可寻址过渡。 */
@Composable
@OptIn(ExperimentalAnimationApi::class)
internal fun DawnLiveNavHost(navController: NavHostController, builder: NavGraphBuilder.() -> Unit) {
    val reducedMotion = LocalReducedMotion.current
    val direction = LocalLayoutDirection.current
    // 首次组合时 NavHost 尚未附着 Navigator，控制器的栈顶允许为空。
    val topEntry by navController.currentBackStackEntryAsState()
    CompositionLocalProvider(
        LocalLiveNavTopId provides topEntry?.id,
    ) {
        NavHost(
            navController = navController,
            startDestination = "timetable",
            modifier = Modifier.fillMaxSize().clipToBounds().background(MaterialTheme.colorScheme.background),
            enterTransition = {
                when (resolvePageTransitionType(targetState.destination.route)) {
                    DawnPageTransitionType.SPATIAL_PUSH -> DawnMotionTokens.pagePushEnter(reducedMotion, direction)
                    DawnPageTransitionType.MODAL_RISE -> DawnMotionTokens.pageModalEnter(reducedMotion)
                }
            },
            exitTransition = {
                // 底页几何和遮罩都由这次实际盖上来的目的地决定。
                val type = resolvePageTransitionType(targetState.destination.route)
                val geometry = when (type) {
                    DawnPageTransitionType.SPATIAL_PUSH -> DawnMotionTokens.pagePushExit(reducedMotion, direction)
                    DawnPageTransitionType.MODAL_RISE -> DawnMotionTokens.pageModalExit(reducedMotion)
                }
                if (reducedMotion) geometry else {
                    val veil = livePageVeil(type, popping = false)
                    geometry + veilOut(
                        animationSpec = tween(veil.durationMillis, easing = DawnMotionTokens.EaseOutStrong),
                        targetColor = Color.Black.copy(alpha = veil.alpha),
                        matchParentSize = false,
                    )
                }
            },
            popEnterTransition = {
                // 快速连退或取消手势时仍取动画实际离开的页，不读取已弹出的栈历史。
                val type = resolvePageTransitionType(initialState.destination.route)
                val geometry = when (type) {
                    DawnPageTransitionType.SPATIAL_PUSH -> DawnMotionTokens.pagePushPopEnter(reducedMotion, direction)
                    DawnPageTransitionType.MODAL_RISE -> DawnMotionTokens.pageModalPopEnter(reducedMotion)
                }
                if (reducedMotion) geometry else {
                    val veil = livePageVeil(type, popping = true)
                    geometry + unveilIn(
                        animationSpec = tween(veil.durationMillis, easing = DawnMotionTokens.EaseOutStrong),
                        initialColor = Color.Black.copy(alpha = veil.alpha),
                        matchParentSize = false,
                    )
                }
            },
            popExitTransition = {
                when (resolvePageTransitionType(initialState.destination.route)) {
                    DawnPageTransitionType.SPATIAL_PUSH -> DawnMotionTokens.pagePushPopExit(reducedMotion, direction)
                    DawnPageTransitionType.MODAL_RISE -> DawnMotionTokens.pageModalPopExit(reducedMotion)
                }
            },
            builder = builder,
        )
    }
}

/** 保留原导航参数与目的地所有者，为每个同时绘制的页面提供不透明底色。 */
internal fun NavGraphBuilder.livePage(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    composable(route, arguments = arguments) { entry ->
        LivePageLayer(entry) { content(entry) }
    }
}

@Composable
private fun AnimatedContentScope.LivePageLayer(entry: NavBackStackEntry, content: @Composable () -> Unit) {
    // 目标页进入过程中即可交互，避免转场期间锁死点击/滚动或预测返回取消时误清焦点。
    val active = entry.id == LocalLiveNavTopId.current && transition.targetState == EnterExitState.Visible
    DawnPageInteractionBoundary(
        active = active,
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        content = content,
    )
}

/** 遮罩规格来自与底页几何相同的动效类型和时长。 */
internal data class LivePageVeil(val alpha: Float, val durationMillis: Int)

internal fun livePageVeil(type: DawnPageTransitionType, popping: Boolean): LivePageVeil = when (type) {
    DawnPageTransitionType.SPATIAL_PUSH -> LivePageVeil(
        DawnMotionTokens.PAGE_BG_SCRIM_ALPHA,
        DawnMotionTokens.DURATION_PAGE_SNAPPY_MS,
    )
    DawnPageTransitionType.MODAL_RISE -> LivePageVeil(
        DawnMotionTokens.PAGE_MODAL_BG_SCRIM_ALPHA,
        if (popping) DawnMotionTokens.DURATION_MODAL_EXIT_MS else DawnMotionTokens.DURATION_MODAL_ENTER_MS,
    )
}
