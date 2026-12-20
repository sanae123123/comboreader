import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    // 必须开 compose：@Composable 的接口方法要被 compose 编译器改写成带 Composer 参数的形式，
    // 否则调用方（宿主）按带参签名去找，运行时就 NoSuchMethodError
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.yg.comboreader.ui.api"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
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
    // 界面契约要用 @Composable，给 api 让插件只加一条 compileOnly 就够
    api(libs.compose.runtime)
    // 共享的顶栏 / PageScaffold 也放这里，所有界面插件用的是同一份实现
    api(libs.compose.ui)
    api(libs.compose.foundation)
    api(libs.compose.material3)
    api(libs.compose.material.icons.core)
    api(libs.kotlinx.coroutines.android)
    // Book 是阅读器契约的参数类型
    api(project(":book-api"))
}
