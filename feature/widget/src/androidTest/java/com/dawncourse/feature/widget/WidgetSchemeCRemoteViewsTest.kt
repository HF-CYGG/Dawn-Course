package com.dawncourse.feature.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dawncourse.core.domain.model.Course
import com.dawncourse.feature.widget.policy.WidgetContentSource
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 用实际 RemoteViews 测量短卡与最小容器，无需绑定桌面实例。 */
@OptIn(ExperimentalGlanceApi::class)
@RunWith(AndroidJUnit4::class)
class WidgetSchemeCRemoteViewsTest {
    @Test
    fun minimumBarKeepsCourseReadableAndFullyClickable(): Unit = runBlocking {
        val context = scaledContext()
        val size = DpSize(110.dp, 50.dp)
        val remoteViews = LayoutProbeWidget().compose(context, size = size)
        withContext(Dispatchers.Main) {
            val host = FrameLayout(context)
            host.addView(remoteViews.apply(context, host))
            host.layoutAt(size)
            host.assertVisibleCourse(minWidth = 76)
            host.assertActionTarget(FIRST_COURSE, minWidth = 100f) { FIRST_COURSE in it }
        }
    }

    @Test
    fun shortStandardCardShowsFirstCourseAndHas48DpDayToggle() = runBlocking {
        for ((width, locale) in listOf(190.dp to Locale.SIMPLIFIED_CHINESE, 200.dp to Locale.ENGLISH)) {
            val context = scaledContext(locale)
            val size = DpSize(width, 110.dp)
            val remoteViews = LayoutProbeWidget().compose(context, size = size)
            withContext(Dispatchers.Main) {
                val host = FrameLayout(context)
                host.addView(remoteViews.apply(context, host))
                host.layoutAt(size)
                host.assertVisibleCourse(minWidth = 60)
                assertTrue(host.descendants().filterIsInstance<TextView>().none { it.text.toString() == SECOND_COURSE })
                val toggle = host.assertActionTarget(context.getString(R.string.widget_scheme_show_tomorrow))
                val title = host.descendants().filterIsInstance<TextView>().first { it.text.isNotBlank() }
                val titleBounds = host.boundsOf(title)
                assertTrue("标准卡标题可见宽度不足 $titleBounds", titleBounds.width() >= host.px(48f))
                assertFalse("操作不能覆盖标题 $titleBounds", Rect.intersects(titleBounds, toggle))
            }
        }
    }

    @Test
    fun standardHeightCardPlacesDayToggleNearTop() = runBlocking {
        val context = scaledContext()
        val size = DpSize(190.dp, 168.dp)
        val remoteViews = LayoutProbeWidget().compose(context, size = size)
        withContext(Dispatchers.Main) {
            val host = FrameLayout(context)
            host.addView(remoteViews.apply(context, host))
            host.layoutAt(size)
            val toggle = host.assertActionTarget(context.getString(R.string.widget_scheme_show_tomorrow))
            assertTrue("标准卡切换热区距离顶边过远 $toggle", toggle.top <= host.px(5f))
            host.assertVisibleCourse(minWidth = 60)
        }
    }

    @Test
    fun remoteViewsClickPersistsBothDirectionsForItsOwnInstance() = runBlocking {
        val context = scaledContext()
        val size = DpSize(190.dp, 168.dp)
        val today = LocalDate.now()
        val probe = LayoutProbeWidget(date = today, todayFinished = true)
        val other = LayoutProbeWidget(date = today, todayFinished = true)
        val firstFrame = probe.compose(context, size = size)
        other.compose(context, size = size)
        val showToday = context.getString(R.string.widget_scheme_show_today)
        val showTomorrow = context.getString(R.string.widget_scheme_show_tomorrow)
        try {
            // 独立预览 ID 不设真实 Launcher 绑定。这里走实际 PendingIntent、Glance 广播和实例持久化，
            // 再由测试宿主使用写入结果合成下一帧。真实 Glance 会话重投由安装版验收覆盖。
            withContext(Dispatchers.Main) {
                val host = FrameLayout(context)
                host.addView(firstFrame.apply(context, host))
                host.layoutAt(size)
                host.assertTextVisible(SECOND_COURSE)
                assertTrue(host.actionTarget(showToday).performClick())
            }
            val todayState = awaitDay(context, probe.id, today, WidgetSelectedDay.TODAY)
            assertEquals(WidgetBinding(), WidgetBinding.readFrom(todayState))
            assertNull(widgetSelectedDay(readState(context, other.id), today))

            val todayFrame = probe.compose(context, id = probe.id, size = size, state = todayState)
            withContext(Dispatchers.Main) {
                val host = FrameLayout(context)
                host.addView(todayFrame.apply(context, host))
                host.layoutAt(size)
                host.assertTextVisible(context.getString(R.string.widget_empty_no_classes_today))
                assertTrue(host.actionTarget(showTomorrow).performClick())
            }
            val tomorrowState = awaitDay(context, probe.id, today, WidgetSelectedDay.TOMORROW)
            val tomorrowFrame = probe.compose(context, id = probe.id, size = size, state = tomorrowState)
            withContext(Dispatchers.Main) {
                val host = FrameLayout(context)
                host.addView(tomorrowFrame.apply(context, host))
                host.layoutAt(size)
                host.assertTextVisible(SECOND_COURSE)
                host.assertActionTarget(showToday)
            }
            assertNull(widgetSelectedDay(readState(context, other.id), today))
        } finally {
            updateAppWidgetState(context, probe.id) { it.clear() }
        }
    }

    private suspend fun readState(context: Context, id: GlanceId): Preferences =
        getAppWidgetState(context, PreferencesGlanceStateDefinition, id)

    private suspend fun awaitDay(
        context: Context,
        id: GlanceId,
        date: LocalDate,
        day: WidgetSelectedDay,
    ): Preferences = withTimeout(5_000L) {
        var preferences = readState(context, id)
        while (widgetSelectedDay(preferences, date) != day) {
            delay(25L)
            preferences = readState(context, id)
        }
        preferences
    }

    private fun scaledContext(locale: Locale = Locale.SIMPLIFIED_CHINESE): Context {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        return target.createConfigurationContext(Configuration(target.resources.configuration).apply {
            fontScale = 1.5f
            setLocale(locale)
        })
    }

    private fun FrameLayout.assertTextVisible(text: String) {
        val label = descendants().filterIsInstance<TextView>().first { it.text.toString() == text }
        val bounds = boundsOf(label)
        assertTrue("$text 被卡片边界裁切 $bounds", bounds.width() > 0 && bounds.height() > 0 && bounds.bottom <= height)
    }

    private fun FrameLayout.assertVisibleCourse(minWidth: Int) {
        val course = descendants().filterIsInstance<TextView>().first { it.text.toString() == FIRST_COURSE }
        val bounds = boundsOf(course)
        assertTrue("课程宽度不足 $bounds", bounds.width() >= px(minWidth.toFloat()))
        assertTrue("课程被卡片边界裁切 $bounds", bounds.height() > 0 && bounds.top >= 0 && bounds.bottom <= height)
    }

    private fun FrameLayout.assertActionTarget(
        description: String,
        minWidth: Float = 48f,
        matchesDescription: (String) -> Boolean = { it == description },
    ): Rect {
        val target = actionTarget(description, matchesDescription)
        assertTrue("$description 的点击目标不可用", target.isEnabled && target.visibility == View.VISIBLE)
        val bounds = boundsOf(target)
        assertTrue("$description 的触控区不足 $bounds", bounds.width() >= px(minWidth) && bounds.height() >= px(48f))
        assertTrue(
            "$description 的触控区超出小组件 $bounds",
            bounds.left >= 0 && bounds.top >= 0 && bounds.right <= width && bounds.bottom <= height,
        )
        return bounds
    }

    private fun FrameLayout.actionTarget(
        description: String,
        matchesDescription: (String) -> Boolean = { it == description },
    ): View {
        val labelled = descendants().firstOrNull { view ->
            view.contentDescription?.toString()?.let(matchesDescription) == true
        } ?: throw AssertionError("找不到读屏标签 $description。${describeActions()}")
        // Glance 1.1.1 将点击移到用于波纹的外层 Box，读屏标签留在原节点。
        return generateSequence(labelled) { it.parent as? View }
            .takeWhile { it !== this }
            .firstOrNull { it.hasOnClickListeners() }
            ?: throw AssertionError("$description 的节点及组件内祖先没有点击监听器。${describeActions()}")
    }

    private fun FrameLayout.describeActions(): String = descendants()
        .filter { it.contentDescription != null || it.hasOnClickListeners() }
        .joinToString(separator = "; ") { view ->
            "${view.javaClass.simpleName}#${view.id} parent=${(view.parent as? View)?.id} " +
                "label=${view.contentDescription} listener=${view.hasOnClickListeners()} bounds=${boundsOf(view)}"
        }

    private fun FrameLayout.boundsOf(view: View): Rect = Rect(0, 0, view.width, view.height).apply {
        offsetDescendantRectToMyCoords(view, this)
    }

    private fun FrameLayout.layoutAt(size: DpSize) {
        val w = px(size.width.value)
        val h = px(size.height.value)
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
    }

    private fun View.px(dp: Float): Int = (dp * resources.displayMetrics.density).roundToInt()

    private fun View.descendants(): Sequence<View> = sequence {
        val view = this@descendants
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(view.getChildAt(index).descendants())
        }
    }

    private class LayoutProbeWidget(
        private val date: LocalDate = LocalDate.now(),
        private val todayFinished: Boolean = false,
    ) : GlanceAppWidget() {
        lateinit var id: GlanceId
            private set

        override suspend fun provideGlance(context: Context, id: GlanceId) {
            this.id = id
            val items = if (todayFinished) emptyList() else {
                listOf(courseItem(1, FIRST_COURSE, date), courseItem(2, SECOND_COURSE, date))
            }
            val tomorrowItems = listOf(courseItem(3, SECOND_COURSE, date.plusDays(1)).copy(status = CourseLiveStatus.TOMORROW))
            val timeline = WidgetTimeline(
                profileId = 1,
                displayCourses = items.map { it.row.course },
                today = date,
                currentWeek = 8,
                sectionTimes = emptyList(),
                emptyMessage = null,
                isBeforeSemesterStart = false,
                nextUpdateMillis = null,
                sourceCourseCount = items.size,
                displayItems = items,
                todayItems = items,
                tomorrowItems = tomorrowItems,
                tomorrowWeek = 9,
                isTodayFinished = todayFinished,
                semesterId = 1,
            )
            provideContent {
                val preferences = currentState<Preferences?>() ?: emptyPreferences()
                SchemeCWidget(1, WidgetBinding.readFrom(preferences), WidgetTimelineResolution(timeline, WidgetContentSource.DATABASE), preferences)
            }
        }

        private fun courseItem(id: Long, name: String, date: LocalDate): WidgetCourseItem {
            val course = Course(
                id = id, name = name, location = "教学主楼东区 B 座负一层阶梯教室 104", dayOfWeek = date.dayOfWeek.value,
                startSection = 1, duration = 2, startWeek = 1, endWeek = 18,
            )
            return WidgetCourseItem(
                row = WidgetCourseRow(course, date),
                courseId = id,
                name = name,
                location = course.location,
                teacher = "",
                startTimeText = "08:00",
                endTimeText = "09:45",
                accentColorLight = Color.Blue,
                accentColorDark = Color.Cyan,
                status = CourseLiveStatus.UPCOMING,
                minutesUntilStart = null,
                progressPercent = 0,
            )
        }
    }

    private companion object {
        const val FIRST_COURSE = "中国特色社会主义理论体系概论（实践强化课程）"
        const val SECOND_COURSE = "实验课"
    }
}
