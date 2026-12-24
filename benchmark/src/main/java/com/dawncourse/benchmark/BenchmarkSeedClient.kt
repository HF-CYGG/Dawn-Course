package com.dawncourse.benchmark

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileInputStream

/**
 * 仅供 Macrobenchmark 使用的 Debug provider 客户端。
 *
 * Provider 只注册在 app 的 benchmark 相关构建类型中，因此不会出现在 release manifest。
 */
internal object BenchmarkSeedClient {
    const val TARGET_PACKAGE = "com.dawncourse.app.macrobenchmark"
    private const val AUTHORITY = "$TARGET_PACKAGE.benchmark"
    private val uri = Uri.parse("content://$AUTHORITY")

    /** 在测试规则启动目标、复位编译状态或落盘种子前校验已安装的隔离 Provider。 */
    fun checkTargetManifest() {
        val context = InstrumentationRegistry.getInstrumentation().context
        val permission = "$TARGET_PACKAGE.permission.BENCHMARK_SEED"
        val provider = checkNotNull(context.packageManager.resolveContentProvider(AUTHORITY, 0)) {
            "The isolated benchmark provider is missing"
        }
        check(provider.packageName == TARGET_PACKAGE && provider.name == "com.dawncourse.app.benchmark.BenchmarkSeedProvider" &&
            provider.writePermission == permission && context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        ) { "The installed benchmark provider or signature permission does not match $TARGET_PACKAGE" }
    }

    fun seedCourses(): Int = call("seed_courses").getInt("course_count")

    fun buildWidgetTimeline(): Int = call("widget_data_build").getInt("course_count")

    /** 冷启动夹具从空准备页落盘，避免 MainActivity 提前读取或自动刷新快照。 */
    fun seedStartup(snapshotHit: Boolean): Int {
        ensureTargetProcessRunning(SETUP_ACTIVITY)
        val seed = call(if (snapshotHit) "seed_snapshot_hit" else "seed_snapshot_miss", launch = false)
        check(seed.getInt("course_count") >= 120) { "Incomplete startup fixture" }
        return seed.getInt("snapshot_protocol_version").also {
            check(it > 0) { "Missing startup snapshot protocol version" }
        }
    }

    /** 查询当前已 resume 的 MainActivity，原地读取且不借助 Activity 启动。 */
    fun resumedActivity(): ActivityIdentity? {
        val result = call("resumed_activity", launch = false)
        val pid = result.getInt("pid")
        val activity = result.getInt("activity_generation")
        return if (pid > 0 && activity > 0) ActivityIdentity(pid, activity) else null
    }

    data class ActivityIdentity(val pid: Int, val generation: Int)

    private fun call(method: String, launch: Boolean = true): Bundle {
        if (launch) ensureTargetProcessRunning(TARGET_ACTIVITY)
        return requireNotNull(
            InstrumentationRegistry.getInstrumentation()
                .context
                .contentResolver
                .call(uri, method, null, null)
        ) { "Benchmark seed provider did not return a result for $method" }
    }

    /** HyperOS 会阻止后台测试包直接唤醒目标 Provider，Shell 显式启动不受该限制。 */
    private fun ensureTargetProcessRunning(activity: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val output = instrumentation.uiAutomation
            .executeShellCommand("am start -W -n $activity")
            .use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).bufferedReader().use { reader ->
                    reader.readText()
                }
            }
        check(output.lineSequence().any { line -> line.trim() == "Status: ok" }) {
            "Unable to start benchmark target before calling its provider: $output"
        }
    }

    private const val TARGET_ACTIVITY = "$TARGET_PACKAGE/com.dawncourse.app.MainActivity"
    private const val SETUP_ACTIVITY = "$TARGET_PACKAGE/com.dawncourse.app.benchmark.BenchmarkSetupActivity"
}

/** connected 测试必须由已隔离单一设备的负责人显式启用。 */
internal fun requireIsolatedBenchmarkTarget() {
    check(InstrumentationRegistry.getArguments().getString("dawn.benchmark.isolatedTarget") == "true") {
        "Dawn benchmark requires a dedicated device and dawn.benchmark.isolatedTarget=true"
    }
    BenchmarkSeedClient.checkTargetManifest()
}
