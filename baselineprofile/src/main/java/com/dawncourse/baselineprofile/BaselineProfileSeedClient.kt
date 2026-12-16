package com.dawncourse.baselineprofile

import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileInputStream

/** 仅供 Baseline Profile 生成器调用的 benchmark-only 数据种子 Provider 客户端。 */
internal object BaselineProfileSeedClient {
    val targetPackage: String
        get() = checkNotNull(InstrumentationRegistry.getArguments().getString("dawn.benchmark.targetPackage"))
            .also { check(it in ISOLATED_PACKAGES) { "Unexpected Dawn Profile target package" } }

    /** 核验当前变体的安装身份与 signature 权限。 */
    fun checkTargetManifest() {
        val context = InstrumentationRegistry.getInstrumentation().context
        val target = targetPackage
        val permission = "$target.permission.BENCHMARK_SEED"
        val provider = checkNotNull(context.packageManager.resolveContentProvider("$target.benchmark", 0)) {
            "The isolated Profile provider is missing"
        }
        check(provider.packageName == target && provider.name == "com.dawncourse.app.benchmark.BenchmarkSeedProvider" &&
            provider.writePermission == permission && context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        ) { "The installed Profile provider or signature permission does not match $target" }
    }

    /** Startup Profile 从快照命中入口采集，其余旅程保留原基表夹具。 */
    fun seedCourses(snapshotHit: Boolean): Int = if (snapshotHit) {
        callProvider("seed_snapshot_hit", SETUP_ACTIVITY).getInt("course_count")
    } else {
        callProvider("seed_courses").getInt("course_count")
    }

    fun buildWidgetTimeline(): Int = callProvider("widget_data_build").getInt("course_count")

    private fun callProvider(method: String, activity: String = TARGET_ACTIVITY): Bundle {
        ensureTargetProcessRunning(activity)
        return requireNotNull(
            InstrumentationRegistry.getInstrumentation()
                .context
                .contentResolver
                .call(Uri.parse("content://$targetPackage.benchmark"), method, null, null)
        ) { "Baseline Profile seed provider did not return a result for $method" }
    }

    /** HyperOS 会阻止后台测试包直接唤醒目标 Provider，Shell 显式启动不受该限制。 */
    private fun ensureTargetProcessRunning(activity: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val output = instrumentation.uiAutomation
            .executeShellCommand("am start -W -n $targetPackage/$activity")
            .use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).bufferedReader().use { reader ->
                    reader.readText()
                }
            }
        check(output.lineSequence().any { line -> line.trim() == "Status: ok" }) {
            "Unable to start benchmark target before calling its provider: $output"
        }
    }

    private const val TARGET_ACTIVITY = "com.dawncourse.app.MainActivity"
    private const val SETUP_ACTIVITY = "com.dawncourse.app.benchmark.BenchmarkSetupActivity"
    private val ISOLATED_PACKAGES = setOf("com.dawncourse.app.profilecollector", "com.dawncourse.app.profilebenchmark")
}
