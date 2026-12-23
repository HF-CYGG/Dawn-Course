package com.dawncourse.app

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.unveilIn
import androidx.compose.animation.veilOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.DefaultNavTransitions
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import com.dawncourse.core.ui.components.DawnPageInteractionBoundary
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnPageTransitionType
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette

private val LocalLiveNavTopId = compositionLocalOf<String?> { null }
private val LocalSyncBackupEdgeTracker = compositionLocalOf<((Boolean) -> Unit)?> { null }
private val LocalSyncBackupRootActive = compositionLocalOf { false }

/** 只装饰实时页面。返回手势、取消及提交沿用 NavHost 的同一个可寻址过渡。 */
@Composable
@OptIn(ExperimentalAnimationApi::class)
internal fun DawnLiveNavHost(navController: NavHostController, builder: NavGraphBuilder.() -> Unit) {
    val reducedMotion = LocalReducedMotion.current
    val direction = LocalLayoutDirection.current
    // 首次组合时 NavHost 尚未附着 Navigator，控制器的栈顶允许为空。
    val topEntry by navController.currentBackStackEntryAsState()
    // 同步中心（fromSyncBackup=true）存活于转场树期间，根容器与对应页垫冷灰阶底色，避免淡出透白漂白。
    var syncBackupOverlayCount by remember { mutableIntStateOf(0) }
    val trackSyncBackupOverlay = remember {
        { active: Boolean -> syncBackupOverlayCount += if (active) 1 else -1 }
    }
    val syncBackupRootActive = isSyncBackupEduEntry(topEntry) || syncBackupOverlayCount > 0
    val syncSurfaceL0 = rememberDawnSyncBackupPalette().surfaceL0
    val rootBackground = if (syncBackupRootActive) syncSurfaceL0 else MaterialTheme.colorScheme.background
    CompositionLocalProvider(
        LocalLiveNavTopId provides topEntry?.id,
        LocalSyncBackupEdgeTracker provides trackSyncBackupOverlay,
        LocalSyncBackupRootActive provides syncBackupRootActive,
    ) {
        // 普通与预测返回都使用动画的实际页面对，避免手势取消或快速连退时误用栈历史。
        val pagePopEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
            resolvePagePopEnterTransition(
                initialState.destination.route,
                targetState.destination.route,
                reducedMotion,
                direction,
            )
        }
        val pagePopExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
            when (resolvePagePopTransitionType(initialState.destination.route, targetState.destination.route)) {
                DawnPageTransitionType.SPATIAL_PUSH -> DawnMotionTokens.pagePushPopExit(reducedMotion, direction)
                DawnPageTransitionType.MODAL_RISE -> DawnMotionTokens.pageModalPopExit(reducedMotion)
            }
        }
        NavHost(
            navController = navController,
            startDestination = "timetable",
            modifier = Modifier.fillMaxSize().clipToBounds().background(rootBackground),
            enterTransition = enter@{
                if (isSyncBackupEduEdge(initialState, targetState)) {
                    return@enter if (reducedMotion) fadeIn(tween(DawnMotionTokens.DURATION_REDUCED_MS)) else
                        slideInHorizontally(syncDrawerSpec()) { it * direction.logicalSign }
                }
                when (resolvePageTransitionType(targetState.destination.route)) {
                    DawnPageTransitionType.SPATIAL_PUSH -> DawnMotionTokens.pagePushEnter(reducedMotion, direction)
                    DawnPageTransitionType.MODAL_RISE -> DawnMotionTokens.pageModalEnter(reducedMotion)
                }
            },
            exitTransition = exit@{
                if (isSyncBackupEduEdge(initialState, targetState)) {
                    return@exit if (reducedMotion) ExitTransition.None else
                        slideOutHorizontally(syncDrawerSpec()) { -syncDrawerParallax(it) * direction.logicalSign } +
                            fadeOut(syncDrawerSpec(), targetAlpha = 0.48f)
                }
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
            popEnterTransition = popEnter@{
                if (isSyncBackupEduEdge(targetState, initialState)) {
                    return@popEnter if (reducedMotion) EnterTransition.None else
                        slideInHorizontally(syncDrawerSpec()) { -syncDrawerParallax(it) * direction.logicalSign } +
                            fadeIn(syncDrawerSpec(), initialAlpha = 0.48f)
                }
                pagePopEnter()
            },
            popExitTransition = popExit@{
                if (isSyncBackupEduEdge(targetState, initialState)) {
                    return@popExit if (reducedMotion) fadeOut(tween(DawnMotionTokens.DURATION_REDUCED_MS)) else
                        slideOutHorizontally(syncDrawerSpec()) { it * direction.logicalSign }
                }
                pagePopExit()
            },
            predictivePopEnterTransition = { swipeEdge ->
                if (usesPagePopForPredictiveBack()) {
                    pagePopEnter()
                } else {
                    DefaultNavTransitions.predictivePopEnterTransition.invoke(this, swipeEdge)
                }
            },
            predictivePopExitTransition = { swipeEdge ->
                if (usesPagePopForPredictiveBack()) {
                    pagePopExit()
                } else {
                    DefaultNavTransitions.predictivePopExitTransition.invoke(this, swipeEdge)
                }
            },
            builder = builder,
        )
    }
}

/** 从实际退场的闹钟条目读取打开来源，手势取消时仍使用同一条目。 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.usesPagePopForPredictiveBack(): Boolean {
    val fromRoute = initialState.destination.route
    return usesPagePopForPredictiveBack(
        fromRoute,
        targetState.destination.route,
        smartAlarmFromSettingsHome = fromRoute == SMART_ALARM_ROUTE &&
            initialState.arguments?.getBoolean(SMART_ALARM_FROM_SETTINGS_HOME_ARG) == true,
    )
}

/** 回主课表及三个首页入口回设置时，预测返回复用普通返回规格。 */
internal fun usesPagePopForPredictiveBack(
    fromRoute: String?,
    toRoute: String?,
    smartAlarmFromSettingsHome: Boolean = false,
): Boolean =
    when (toRoute) {
        "timetable" -> true
        "settings" -> when (fromRoute) {
            SMART_ALARM_ROUTE -> smartAlarmFromSettingsHome
            "collaborate_hub" -> true
            else -> fromRoute?.substringBefore('?') == "transfer_hub"
        }
        else -> false
    }

/** 主课表使用横向返回规格，其余返回边沿用离场页的动效类型。 */
internal fun resolvePagePopTransitionType(fromRoute: String?, toRoute: String?): DawnPageTransitionType =
    if (toRoute == "timetable") DawnPageTransitionType.SPATIAL_PUSH else resolvePageTransitionType(fromRoute)

/** 按实际返回边选择底页入场，几何和遮罩使用同一规格。 */
@OptIn(ExperimentalAnimationApi::class)
internal fun resolvePagePopEnterTransition(
    fromRoute: String?,
    toRoute: String?,
    reducedMotion: Boolean,
    direction: LayoutDirection,
): EnterTransition {
    // 仅从设置根页回主课表时让壁纸和网格原位呈现，由设置页的退场逐步露出。
    if (fromRoute == "settings" && toRoute == "timetable") return EnterTransition.None

    val type = resolvePagePopTransitionType(fromRoute, toRoute)
    val geometry = when (type) {
        DawnPageTransitionType.SPATIAL_PUSH -> DawnMotionTokens.pagePushPopEnter(reducedMotion, direction)
        DawnPageTransitionType.MODAL_RISE -> DawnMotionTokens.pageModalPopEnter(reducedMotion)
    }
    if (reducedMotion) return geometry

    val veil = livePageVeil(type, popping = true)
    return geometry + unveilIn(
        animationSpec = tween(veil.durationMillis, easing = DawnMotionTokens.EaseOutStrong),
        initialColor = Color.Black.copy(alpha = veil.alpha),
        matchParentSize = false,
    )
}

/** 只有同步主页发起并实际与教务页相邻的导航边使用同步动效。 */
private fun isSyncBackupEduEdge(parent: NavBackStackEntry, child: NavBackStackEntry): Boolean =
    parent.destination.route == "settings" && isSyncBackupEduEntry(child)

private fun isSyncBackupEduEntry(entry: NavBackStackEntry?): Boolean =
    entry?.destination?.route?.substringBefore('?') == "edu_sync_center" &&
        entry.arguments?.getBoolean("fromSyncBackup") == true

private val LayoutDirection.logicalSign: Int get() = if (this == LayoutDirection.Ltr) 1 else -1

private fun syncDrawerParallax(width: Int): Int = width / 5

private fun <T> syncDrawerSpec() =
    tween<T>(DawnMotionTokens.DURATION_SYNC_DRAWER_MS, easing = DawnMotionTokens.EaseSyncDrawer)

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
    val isSyncEdu = isSyncBackupEduEntry(entry)
    val tracker = LocalSyncBackupEdgeTracker.current
    if (isSyncEdu && tracker != null) {
        DisposableEffect(entry.id, tracker) {
            tracker(true)
            onDispose { tracker(false) }
        }
    }
    val route = entry.destination.route?.substringBefore('?')
    // 仅在同步备份边或教务同步中心自身使用冷灰阶底色，其余页面维持原主题背景。
    val useSyncSurface = isSyncEdu || (route == "settings" && LocalSyncBackupRootActive.current)
    val pageBackground = if (useSyncSurface) {
        rememberDawnSyncBackupPalette().surfaceL0
    } else {
        MaterialTheme.colorScheme.background
    }
    DawnPageInteractionBoundary(
        active = active,
        modifier = Modifier.fillMaxSize().background(pageBackground),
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
