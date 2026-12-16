plugins {
    alias(libs.plugins.androidTest)
    alias(libs.plugins.baselineProfile)
}

android {
    namespace = "com.dawncourse.baselineprofile"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    targetProjectPath = ":app"

    sourceSets.getByName("main") {
        kotlin.srcDir("src/shared/kotlin")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

baselineProfile {
    // 当前 CI 没有 AOSP Gradle Managed Device；本地/专用性能设备通过连接设备执行。
    useConnectedDevices = true
}

androidComponents {
    onVariants(selector().all()) { variant ->
        // Producer 自插桩变体的 testedApplicationId 指向测试 APK，显式绑定目标 APK。
        val targetPackage = when (variant.buildType) {
            "nonMinifiedRelease" -> "com.dawncourse.app.profilecollector"
            "benchmarkRelease" -> "com.dawncourse.app.profilebenchmark"
            else -> return@onVariants
        }
        variant.manifestPlaceholders.put("dawnBenchmarkTarget", targetPackage)
        variant.instrumentationRunnerArguments.put("dawn.benchmark.targetPackage", targetPackage)
    }
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.uiautomator)
}
