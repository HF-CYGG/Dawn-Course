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
import androidx.datastore.preferences.core.emptyPreferences
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dawncourse.core.domain.model.Course
import com.dawncourse.feature.widget.policy.WidgetContentSource
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
        val context = scaledContext()
        // 同时覆盖实际响应式候选和审查复现的标准卡尺寸。
        for (width in listOf(190.dp, 200.dp)) {
            val size = DpSize(width, 110.dp)
            val remoteViews = LayoutProbeWidget().compose(context, size = size)
            withContext(Dispatchers.Main) {
                val host = FrameLayout(context)
                host.addView(remoteViews.apply(context, host))
                host.layoutAt(size)
                host.assertVisibleCourse(minWidth = 96)
                assertTrue(host.descendants().filterIsInstance<TextView>().none { it.text.toString() == SECOND_COURSE })
                val toggle = host.assertActionTarget(context.getString(R.string.widget_scheme_show_tomorrow))
                val settings = host.assertActionTarget(context.getString(R.string.widget_action_settings_description))
                val title = host.descendants().filterIsInstance<TextView>().first { it.text.isNotBlank() }
                val titleBounds = host.boundsOf(title)
                assertTrue("标准卡标题可见宽度不足 $titleBounds", titleBounds.width() >= host.px(48f))
                assertTrue("两个触控区不能重叠 $toggle $settings", !Rect.intersects(toggle, settings))
                assertTrue("操作不能覆盖标题 $titleBounds", !Rect.intersects(titleBounds, toggle) && !Rect.intersects(titleBounds, settings))
            }
        }
    }

    private fun scaledContext(): Context {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        return target.createConfigurationContext(Configuration(target.resources.configuration).apply { fontScale = 1.5f })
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
        val labelled = descendants().firstOrNull { view ->
            view.contentDescription?.toString()?.let(matchesDescription) == true
        } ?: throw AssertionError("找不到读屏标签 $description。${describeActions()}")
        // Glance 1.1.1 将点击移到用于波纹的外层 Box，读屏标签留在原节点。
        val target = generateSequence(labelled) { it.parent as? View }
            .takeWhile { it !== this }
            .firstOrNull { it.hasOnClickListeners() }
            ?: throw AssertionError("$description 的节点及组件内祖先没有点击监听器。${describeActions()}")
        assertTrue("$description 的点击目标不可用", target.isEnabled && target.visibility == View.VISIBLE)
        val bounds = boundsOf(target)
        assertTrue("$description 的触控区不足 $bounds", bounds.width() >= px(minWidth) && bounds.height() >= px(48f))
        assertTrue(
            "$description 的触控区超出小组件 $bounds",
            bounds.left >= 0 && bounds.top >= 0 && bounds.right <= width && bounds.bottom <= height,
        )
        return bounds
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

    private class LayoutProbeWidget : GlanceAppWidget() {
        override suspend fun provideGlance(context: Context, id: GlanceId) {
            val date = LocalDate.now()
            val items = listOf(courseItem(1, FIRST_COURSE, date), courseItem(2, SECOND_COURSE, date))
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
                semesterId = 1,
            )
            provideContent {
                SchemeCWidget(1, WidgetBinding(), WidgetTimelineResolution(timeline, WidgetContentSource.DATABASE), emptyPreferences())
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
