import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.yg.comboreader.capability.api"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
}

dependencies {
    compileOnly(libs.combolite.core)
    api(libs.kotlinx.coroutines.android)
    // 能力解析需要扫描插件 APK 里的 @Mixin，判断「插件 A 的 mixin 目标是插件 B」。
    implementation(project(":patch-api"))
}
