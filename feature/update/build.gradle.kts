plugins {
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.hiltAndroid)
    alias(libs.plugins.ksp)
    alias(libs.plugins.composeCompiler)
}

android {
    namespace = "com.dawncourse.feature.update"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("proguard-rules.pro")
        // 只嵌入经审核的公共 APK 跳转来源，签名地址本身仍由清单提供。
        val configuredRedirectOrigins = providers.gradleProperty("STATIC_ANDROID_APK_REDIRECT_ORIGINS")
            .orElse(providers.environmentVariable("STATIC_ANDROID_APK_REDIRECT_ORIGINS"))
            .orElse("").get()
        val redirectOrigins = (listOf(
            "https://release-assets.githubusercontent.com",
            "https://asset.cnb.cool",
            "https://file-cdn.gitcode.com"
        ) + configuredRedirectOrigins.split(','))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
        buildConfigField("String", "STATIC_ANDROID_APK_REDIRECT_ORIGINS", "\"$redirectOrigins\"")
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // kotlinOptions 块已移除：built-in Kotlin 下 jvmTarget 默认等于
    // 上面的 compileOptions.targetCompatibility，无需重复声明
}

dependencies {
    implementation(project(":core:domain"))
    implementation(project(":core:ui"))

    implementation(libs.core.ktx)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    implementation(platform(libs.compose.bom))
    implementation(libs.ui)
    implementation(libs.ui.graphics)
    implementation(libs.ui.tooling.preview)
    implementation(libs.material3)
    implementation(libs.material.icons.extended)

    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.retrofit)
    implementation(libs.converter.gson)
    implementation(libs.okhttp)
    implementation(libs.logging.interceptor)

    // 单元测试（纯 JVM 测试）
    testImplementation(libs.junit)
    // 端到端复现 issue #115：需要真实 OkHttpClient + TLS 服务端，而非仅业务层 mock
    testImplementation(libs.mockwebserver)
    testImplementation(libs.okhttp.tls)
}
