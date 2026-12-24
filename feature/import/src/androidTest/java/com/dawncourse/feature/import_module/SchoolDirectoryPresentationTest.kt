package com.dawncourse.feature.import_module

import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogSchool
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 验证 Android ICU 的目录展示规则和选校抽屉的触底手势。 */
@RunWith(AndroidJUnit4::class)
class SchoolDirectoryPresentationTest {
    @Test
    fun pinyinGroupsAndStableIds() {
        val schools = listOf(
            SchoolCatalogSchool("chuxiong", "楚雄师范学院", emptyList()),
            SchoolCatalogSchool("chongqing", "重庆大学", emptyList()),
            SchoolCatalogSchool("beijing", "北京大学", emptyList()),
            SchoolCatalogSchool("anqing", "安庆师范大学", emptyList()),
            SchoolCatalogSchool("anhui-2", "安徽大学", emptyList()),
            SchoolCatalogSchool("anhui-1", "安徽大学", emptyList()),
            SchoolCatalogSchool("chengdu", "成都大学", emptyList()),
            SchoolCatalogSchool("number", "123 学院", emptyList()),
            SchoolCatalogSchool("unknown", "Ω 学院", emptyList()),
        )
        val groups = groupDirectorySchools(schools)
        assertEquals(listOf("A", "B", "C", "#"), groups.map { it.letter })
        assertEquals(listOf("anhui-1", "anhui-2", "anqing"), groups[0].schools.map { it.id })
        assertEquals(listOf("成都大学", "重庆大学", "楚雄师范学院"), groups[2].schools.map { it.name })
        assertEquals(setOf("number", "unknown"), groups[3].schools.map { it.id }.toSet())
    }

    /** 搜索前后都显示 A、B，但 A 组少一所时 B 必须跳到新标题位置。 */
    @Test
    fun searchUpdatesHeaderIndexWithoutChangingLetters() {
        val catalog = SchoolCatalogSnapshot(
            version = 1,
            revision = 1,
            schools = listOf(
                SchoolCatalogSchool("anqing", "安庆师范大学", emptyList()),
                SchoolCatalogSchool("anhui", "安徽大学", listOf("目标学校")),
                SchoolCatalogSchool("beijing", "北京大学", listOf("目标学校")),
            ),
            adapters = emptyList(),
            source = SchoolCatalogSource.BUNDLED,
        )
        val before = groupDirectorySchools(searchDirectorySchools(catalog, ""))
        val after = groupDirectorySchools(searchDirectorySchools(catalog, "目标学校"))
        assertEquals(listOf("A", "B"), before.map { it.letter })
        assertEquals(before.map { it.letter }, after.map { it.letter })
        assertEquals(mapOf("A" to 0, "B" to 3), directoryGroupHeaderIndices(before))
        assertEquals(mapOf("A" to 0, "B" to 2), directoryGroupHeaderIndices(after))
    }

    @Test
    fun searchMatchesNameAliasAndEntryUrl() {
        val school = SchoolCatalogSchool("s", "重庆大学", listOf("重大"))
        val adapter = SchoolCatalogAdapter(
            id = "entry", schoolId = "s", name = "入口", studentType = "undergraduate",
            campus = null, provider = "ZF", loginUrl = "https://example.edu/login",
            loginOrigins = emptyList(), captureOrigins = emptyList(), capturePathPrefixes = emptyList(),
            mode = SchoolCatalogMode.WEB, status = SchoolCatalogStatus.TRIAL,
            evidenceUrl = null, entryCheckedOn = null, parserCheckedOn = null,
        )
        val catalog = SchoolCatalogSnapshot(1, 1, listOf(school), listOf(adapter), SchoolCatalogSource.BUNDLED)
        listOf("重庆", "重大", "EXAMPLE.EDU", "重大 login").forEach { query ->
            assertEquals(listOf("s"), searchDirectorySchools(catalog, query).map { it.id })
        }
        assertEquals(emptyList<SchoolCatalogSchool>(), searchDirectorySchools(catalog, "不存在"))
    }

    /** 在选校抽屉的末组验证上拖余量，并以反向滚动确认触摸实际命中列表。 */
    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun bottomDragSkipsEdgeEffectAndAllowsReverseScroll() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        val bottomPull = AtomicBoolean()
        val lastSchool = SchoolCatalogSchool("zulu", "Zulu University", emptyList())
        val schools = List(24) { SchoolCatalogSchool("alpha-$it", "Alpha University $it", emptyList()) } + lastSchool
        val catalog = SchoolCatalogSnapshot(1, 1, schools, emptyList(), SchoolCatalogSource.BUNDLED)

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        CompositionLocalProvider(LocalOverscrollFactory provides DirectoryOverscrollProbe(bottomPull)) {
                            SchoolDirectoryDialog(
                                state = ImportUiState(schoolCatalog = catalog),
                                onDismiss = {},
                                onGenericWeb = {},
                                onRefresh = {},
                                onOpen = {},
                                onFile = {},
                                onGenericFile = {},
                            )
                        }
                    }
                }
            }

            val indexLabel = instrumentation.targetContext.getString(R.string.directory_index_label)
            val index = automation.awaitDirectoryNode(indexLabel)
            val lastGroup = Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 1f)
            }
            assertTrue(index.performAction(AccessibilityAction.ACTION_SET_PROGRESS.id, lastGroup))
            fun awaitBottomRow() = automation.awaitDirectoryNode(lastSchool.name, "末行应位于可回滚的列表底部") { row ->
                val actions = row.directoryList()?.actionList.orEmpty()
                AccessibilityAction.ACTION_SCROLL_BACKWARD in actions &&
                    AccessibilityAction.ACTION_SCROLL_FORWARD !in actions
            }

            val lastRow = awaitBottomRow()
            val viewport = requireNotNull(lastRow.directoryList()).screenBounds()
            val row = lastRow.screenBounds()
            val touchSlop = ViewConfiguration.get(instrumentation.targetContext).scaledTouchSlop
            // 从真实末行按下；反向拖动后仍留出观察末行位置的空间。
            val distance = minOf(
                (row.exactCenterY() - viewport.top) * 0.75f,
                (viewport.bottom - row.bottom) * 0.75f,
            )
            assertTrue("末行周围应有超过触摸阈值的拖动空间", distance > 3 * touchSlop)
            automation.dragDirectory(row.exactCenterX(), row.exactCenterY(), row.exactCenterY() - distance)

            val reverseRow = awaitBottomRow()
            val reverseBounds = reverseRow.screenBounds()
            val reverseViewport = requireNotNull(reverseRow.directoryList()).screenBounds()
            val reverseOffset = reverseBounds.top - reverseViewport.top
            automation.dragDirectory(
                reverseBounds.exactCenterX(), reverseBounds.exactCenterY(), reverseBounds.exactCenterY() + distance,
            )
            // 列表自身滚动会改变末行相对视口的位置，抽屉整体位移则不会。
            automation.awaitDirectoryNode(lastSchool.name, "反向拖动后末行应在列表内向下移动") { movedRow ->
                val movedViewport = movedRow.directoryList()?.screenBounds() ?: return@awaitDirectoryNode false
                movedRow.screenBounds().top - movedViewport.top > reverseOffset + touchSlop
            }
            assertFalse("列表触底后把上拖余量交给了边缘效果", bottomPull.get())
        }
    }

    /** 刷新实际无障碍节点，等待属性或坐标达到预期。 */
    private fun UiAutomation.awaitDirectoryNode(
        label: String,
        failureMessage: String = "未找到目录控件 $label",
        condition: (AccessibilityNodeInfo) -> Boolean = { true },
    ): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            val node = rootInActiveWindow?.findDirectoryNode(label)
            if (node != null && node.refresh() && condition(node)) return node
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        error(failureMessage)
    }

    private fun AccessibilityNodeInfo.directoryList(): AccessibilityNodeInfo? =
        generateSequence(parent) { it.parent }.firstOrNull { it.isScrollable && it.refresh() }

    private fun AccessibilityNodeInfo.screenBounds(): Rect = Rect().also(::getBoundsInScreen)

    private fun AccessibilityNodeInfo.findDirectoryNode(label: String): AccessibilityNodeInfo? {
        if (isVisibleToUser && (text?.toString() == label || contentDescription?.toString() == label)) return this
        for (index in 0 until childCount) {
            getChild(index)?.findDirectoryNode(label)?.let { return it }
        }
        return null
    }

    /** 抬手前清空滑动速度，避免惯性阶段影响反向拖动的断言。 */
    private fun UiAutomation.dragDirectory(x: Float, fromY: Float, toY: Float) {
        val downTime = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue(injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, fromY)
        for (step in 1..8) {
            SystemClock.sleep(16)
            send(MotionEvent.ACTION_MOVE, fromY + (toY - fromY) * (step / 8f))
        }
        SystemClock.sleep(120)
        send(MotionEvent.ACTION_MOVE, toY)
        send(MotionEvent.ACTION_UP, toY)
    }

    /** 透传真实滚动，仅记录分发给边缘效果的触底余量。 */
    @OptIn(ExperimentalFoundationApi::class)
    private data class DirectoryOverscrollProbe(val bottomPull: AtomicBoolean) : OverscrollFactory {
        override fun createOverscrollEffect(): OverscrollEffect = object : OverscrollEffect {
            override val node = object : Modifier.Node() {}
            override val isInProgress = false

            override fun applyToScroll(
                delta: Offset,
                source: NestedScrollSource,
                performScroll: (Offset) -> Offset,
            ): Offset {
                val consumed = performScroll(delta)
                if (source == NestedScrollSource.UserInput && delta.y - consumed.y < -0.5f) {
                    bottomPull.set(true)
                }
                return consumed
            }

            override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
                performFling(velocity)
            }
        }
    }
}
