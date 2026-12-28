import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.yg.comboreader.plugin.update"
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

    buildFeatures {
        compose = true
    }
}

dependencies {
    compileOnly(libs.combolite.core)
    compileOnly(project(":ui-api"))
    compileOnly(project(":update-api"))
    compileOnly(project(":patch-api"))
    compileOnly(libs.koin.core)
    compileOnly(libs.compose.runtime)
    compileOnly(libs.compose.ui)
    compileOnly(libs.compose.foundation)
    compileOnly(libs.compose.material3)
    compileOnly(libs.compose.material.icons.core)
    compileOnly(libs.compose.activity)
    compileOnly(libs.kotlinx.coroutines.android)
    // 宿主已经带了 OkHttp（ComboLite 经 Coil 引入）和 core-ktx；这里只在编译期引用。
    compileOnly("com.squareup.okhttp3:okhttp:4.12.0")
    compileOnly(libs.androidx.core.ktx)
}
