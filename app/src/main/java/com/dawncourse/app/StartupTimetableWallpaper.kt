package com.dawncourse.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntSize
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.AppThemeMode
import com.dawncourse.core.domain.model.StartupSnapshot
import com.dawncourse.core.ui.components.DrawTimetableWallpaper
import com.dawncourse.core.ui.components.TimetableWallpaperFrame
import com.dawncourse.core.ui.components.rememberTimetableWallpaperFrame
import com.dawncourse.core.ui.theme.DawnTheme
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalWallpaperContrastColor
import kotlinx.coroutines.delay

// 可选壁纸的等待上限，独立于提供方的 IPC 和解码取消是否及时。
private const val WALLPAPER_STARTUP_BUDGET_MS = 1_500L

/** 数据策略先决定安全分支，仅主课表启动时等待同一视口的完整壁纸画面。 */
@Composable
internal fun StartupTimetableWallpaper(
    decision: DatabaseStartupUiDecision,
    snapshotSettings: AppSettings?,
    currentSnapshot: StartupSnapshot?,
    liveSettings: AppSettings?,
    enabled: Boolean,
    content: @Composable (DatabaseStartupUiDecision, Boolean, TimetableWallpaperFrame?, () -> Unit) -> Unit,
) {
    if (decision is DatabaseStartupUiDecision.Recovery ||
        decision == DatabaseStartupUiDecision.RootError || decision == DatabaseStartupUiDecision.Blocked
    ) {
        content(decision, decision.keepSplash, null, {})
        return
    }
    var previousRequestSettings by remember { mutableStateOf<AppSettings?>(null) }
    val settings = startupWallpaperRequestSettings(decision, snapshotSettings, liveSettings, previousRequestSettings)
    if (settings == null) {
        content(decision, decision.keepSplash, null, {})
        return
    }
    SideEffect { previousRequestSettings = settings }

    StartupTimetableTheme(settings) {
        // 系统 Splash 会拦截 preDraw。使用根布局的像素约束准备帧，放行只取决于提交的组合。
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val viewport = IntSize(constraints.maxWidth, constraints.maxHeight)
            var visibleSnapshot by remember {
                mutableStateOf<VisibleWallpaperSnapshot?>(null, referentialEqualityPolicy())
            }
            var liveDrawn by remember { mutableStateOf(false) }
            var liveSeed by remember { mutableStateOf<TimetableWallpaperFrame?>(null) }
            // 恢复和外部入口只跳过壁纸准备，实时根始终由同一组合位置创建，以匹配保存的导航栈。
            val preparing = enabled && (!liveDrawn || liveSeed?.matches(settings, viewport) == true)
            val uri = settings.wallpaperUri?.takeUnless(String::isBlank)
            var unavailable by remember(uri) { mutableStateOf(false) }
            val frame = if (preparing) {
                rememberTimetableWallpaperFrame(
                    settings, viewport, waitForProtection = !liveDrawn, fallback = unavailable,
                )
            } else null
            val waiting = !liveDrawn && frame?.ready == false
            val onLiveDrawn = remember {
                {
                    // 放行在首绘前完成。首绘只结束启动预算，避免普通导航恢复再次进入等待。
                    liveDrawn = true
                    visibleSnapshot = null
                }
            }
            if (waiting) {
                // 独立截止协程。回退后移除本轮解码，晚返回的结果没有显示入口。
                LaunchedEffect(uri) {
                    delay(WALLPAPER_STARTUP_BUDGET_MS)
                    unavailable = true
                }
            }

            val previous = visibleSnapshot
            val frameFits = previous?.viewport == viewport
            val display = selectStartupWallpaperDisplay(decision, waiting, previous?.decision, currentSnapshot, frameFits)
            val root = display.root
            if (display.usePreviousFrame && previous != null) {
                CompositionLocalProvider(
                    LocalAppSettings provides previous.settings,
                    LocalWallpaperContrastColor provides previous.contrastColor,
                ) {
                    MaterialTheme(colorScheme = previous.colors, typography = previous.typography) {
                        if (root is DatabaseStartupUiDecision.Splash) {
                            // 数据暂不可展示时只保留背景。课表内容在快照失效的这一帧撤下。
                            content(root, display.keepSplash, null, onLiveDrawn)
                            DrawTimetableWallpaper(previous.frame, Modifier.fillMaxSize())
                        } else {
                            content(root, display.keepSplash, previous.frame, onLiveDrawn)
                        }
                    }
                }
            } else {
                content(root, display.keepSplash, frame.takeUnless { root is DatabaseStartupUiDecision.Splash }, onLiveDrawn)
            }
            val colors = MaterialTheme.colorScheme
            val typography = MaterialTheme.typography
            val contrastColor = LocalWallpaperContrastColor.current
            SideEffect {
                if (uri != null && frame?.unavailable == true) unavailable = true
                when (root) {
                    is DatabaseStartupUiDecision.Snapshot -> {
                        val changed = previous == null || previous.decision.snapshot !== root.snapshot ||
                            previous.frame !== frame || previous.settings != settings || previous.colors != colors ||
                            previous.typography != typography || previous.contrastColor != contrastColor
                        if (!display.usePreviousFrame && frame != null && changed) {
                            visibleSnapshot = VisibleWallpaperSnapshot(
                                root, settings, colors, typography, contrastColor, viewport, frame,
                            )
                        }
                    }
                    DatabaseStartupUiDecision.LiveRoot -> {
                        if (!liveDrawn) {
                            liveSeed = frame
                        } else if (!preparing) {
                            // 视口或壁纸设置变更后，交还给课表页面自己的普通加载路径。
                            liveSeed = null
                        }
                    }
                    else -> Unit
                }
            }
        }
    }
}

/** 数据分支暂时回到 Splash 时沿用原请求身份，保留解码状态和截止协程。 */
internal fun startupWallpaperRequestSettings(
    decision: DatabaseStartupUiDecision,
    snapshotSettings: AppSettings?,
    liveSettings: AppSettings?,
    previousRequest: AppSettings?,
): AppSettings? = when (decision) {
    is DatabaseStartupUiDecision.Snapshot -> snapshotSettings
    DatabaseStartupUiDecision.LiveRoot -> liveSettings
    is DatabaseStartupUiDecision.Splash -> previousRequest
    else -> null
}

internal data class StartupWallpaperDisplay(
    /** 应用本帧显示的数据分支。 */
    val root: DatabaseStartupUiDecision,
    /** 本帧是否仍应保留系统启动画面。 */
    val keepSplash: Boolean,
    /** 是否复用已显示的背景。课表内容须另外满足有效快照条件。 */
    val usePreviousFrame: Boolean = false,
)

/** 数据策略决定安全面与快照有效性，壁纸只协调课表的启动展示。 */
internal fun selectStartupWallpaperDisplay(
    decision: DatabaseStartupUiDecision,
    waiting: Boolean,
    displayedSnapshot: DatabaseStartupUiDecision.Snapshot?,
    currentSnapshot: StartupSnapshot?,
    previousFrameFits: Boolean,
): StartupWallpaperDisplay {
    val keepSnapshot = waiting && previousFrameFits && displayedSnapshot?.snapshot === currentSnapshot
    if (decision is DatabaseStartupUiDecision.Splash) {
        return StartupWallpaperDisplay(decision, displayedSnapshot == null, previousFrameFits)
    }
    if (!waiting || (decision !is DatabaseStartupUiDecision.Snapshot && decision != DatabaseStartupUiDecision.LiveRoot)) {
        return StartupWallpaperDisplay(decision, decision.keepSplash)
    }
    if (keepSnapshot && displayedSnapshot != null) {
        return StartupWallpaperDisplay(displayedSnapshot, keepSplash = false, usePreviousFrame = true)
    }
    return StartupWallpaperDisplay(
        DatabaseStartupUiDecision.Splash(decision.createDatabaseViewModels),
        keepSplash = displayedSnapshot == null,
        usePreviousFrame = previousFrameFits,
    )
}

private data class VisibleWallpaperSnapshot(
    /** 已经提交展示且仍需由运行时重新核对有效性的快照决策。 */
    val decision: DatabaseStartupUiDecision.Snapshot,
    /** 与快照的课表投影一致的设置，如周末列、节次和时间标签。 */
    val settings: AppSettings,
    /** 保留实际展示的色板和字体，交接时无需重新从旧壁纸提取色板。 */
    val colors: ColorScheme,
    val typography: Typography,
    /** 主题为顶栏等组件选定的对比色。 */
    val contrastColor: Color,
    /** 画面成立时的根视口。 */
    val viewport: IntSize,
    /** 与该次快照提交同帧使用的壁纸及前景色。 */
    val frame: TimetableWallpaperFrame,
)

@Composable
private fun StartupTimetableTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val darkTheme = when (settings.themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    DawnTheme(appSettings = settings, darkTheme = darkTheme, content = content)
}
