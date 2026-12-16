plugins {
    alias(libs.plugins.androidTest)
}

android {
    namespace = "com.dawncourse.benchmark"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 显式导出 AndroidX BenchmarkData，和同一迭代的 Dawn Perfetto 证据一并拉取。
        testInstrumentationRunnerArguments["androidx.benchmark.output.enable"] = "true"
        manifestPlaceholders["dawnBenchmarkTarget"] = "com.dawncourse.app.macrobenchmark"
    }

    buildTypes {
        create("benchmark") {
            // 测试 APK 可调试；被测 app 的 benchmark 变体保持非 debuggable。
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.matching { it.name == "connectedBenchmarkAndroidTest" }.configureEach {
    // 启动矩阵共享同一个 minified APK，先核对应用规则进入打包链路。
    dependsOn(":app:verifyPackagedBenchmarkBaselineProfile")
}

androidComponents {
    beforeVariants(selector().all()) { variantBuilder ->
        variantBuilder.enable = variantBuilder.buildType == "benchmark"
    }
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.uiautomator)
}

tasks.register<Exec>("aggregateMacrobenchmarkResults") {
    group = "verification"
    description = "汇总 AndroidX Macrobenchmark、Dawn 启动及首次交互的 Perfetto 证据。"
    commandLine(
        "python",
        rootProject.file("scripts/qa/aggregate_macrobenchmark_results.py").absolutePath,
        "--input-dir",
        layout.buildDirectory.dir("outputs/connected_android_test_additional_output").get().asFile.absolutePath,
        "--output",
        layout.buildDirectory.file("reports/macrobenchmark/summary.json").get().asFile.absolutePath
    )
}
