package com.dawncourse.app.benchmark

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Process
import com.dawncourse.app.MainActivity
import java.util.IdentityHashMap

/** 仅供隔离基准准备进程，保持空页面，避免启动真正的课表。 */
class BenchmarkSetupActivity : Activity()

/** 从 Provider 安装时观察 MainActivity 实例，跨 Home 往返时核对同一进程及对象。 */
internal class BenchmarkActivityProbe : Application.ActivityLifecycleCallbacks {
    @Volatile
    private var resumed: Bundle? = null
    private val instances = IdentityHashMap<Activity, Int>()
    private var generation = 0

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        if (activity is MainActivity) instances[activity] = ++generation
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity is MainActivity) {
            resumed = Bundle().apply {
                putInt("pid", Process.myPid())
                putInt("activity_generation", checkNotNull(instances[activity]))
            }
        }
    }

    override fun onActivityPaused(activity: Activity) {
        if (activity is MainActivity) resumed = null
    }

    fun read(): Bundle = resumed ?: Bundle()

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) {
        instances.remove(activity)
    }
}
