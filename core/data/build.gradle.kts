plugins {
    alias(libs.plugins.androidLibrary)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hiltAndroid)
}

android {
    namespace = "com.dawncourse.core.data"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        val scriptVerifyPublicKey = providers
            .gradleProperty("SCRIPT_VERIFY_PUBLIC_KEY")
            .orElse(providers.environmentVariable("SCRIPT_VERIFY_PUBLIC_KEY"))
            .orElse("")
            .get()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
        buildConfigField("String", "SCRIPT_VERIFY_PUBLIC_KEY", "\"$scriptVerifyPublicKey\"")

        // 静态分发只把公开的 SPKI 公钥和匿名镜像地址写入 APK；CI 环境变量优先覆盖本地 gradle.properties。
        for (name in listOf("STATIC_ANDROID_MANIFEST_PUBLIC_KEY", "STATIC_ANDROID_MIRROR_ROOTS", "STATIC_ADAPTERS_PUBLIC_KEY")) {
            val envValue = providers.environmentVariable(name).map(String::trim).filter(String::isNotEmpty)
            val propValue = providers.gradleProperty(name).map(String::trim).filter(String::isNotEmpty)
            val value = envValue.orElse(propValue).orElse("").get()
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", "\\r")
                .replace("\n", "\\n")
            buildConfigField("String", name, "\"$value\"")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("androidTest").assets.srcDir("schemas")
    }
    // kotlinOptions 块已移除：built-in Kotlin 下 jvmTarget 默认等于
    // 上面的 compileOptions.targetCompatibility，无需重复声明
}

ksp {
    arg("room.schemaLocation", file("schemas").path)
}

dependencies {
    implementation(project(":core:domain"))

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.sqlcipher)
    ksp(libs.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.coroutines.core)
    implementation(libs.coroutines.android)
    
    implementation(libs.datastore.preferences)
    implementation(libs.security.crypto)
    implementation(libs.gson)
    implementation(libs.okhttp)

    implementation(libs.javax.inject)

    testImplementation(libs.junit)
    androidTestImplementation(libs.room.testing)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
