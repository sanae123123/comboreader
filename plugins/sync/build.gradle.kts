import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.yg.comboreader.plugin.sync"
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
    compileOnly(project(":book-api"))
    compileOnly(project(":ui-api"))
    compileOnly(libs.koin.core)
    compileOnly(libs.compose.runtime)
    compileOnly(libs.compose.ui)
    compileOnly(libs.compose.foundation)
    compileOnly(libs.compose.material3)
    compileOnly(libs.compose.material.icons.core)
    compileOnly(libs.compose.activity)
    compileOnly(libs.kotlinx.coroutines.android)
    // 宿主经 ComboLite 的 Coil 依赖已经带上了 OkHttp 4.12.0，插件编译期引用、运行期用宿主的
    compileOnly("com.squareup.okhttp3:okhttp:4.12.0")
    // FTP / SFTP：宿主 app 里以 implementation 引入，插件只编译期引用
    compileOnly("commons-net:commons-net:3.8.0")
    compileOnly("com.github.mwiede:jsch:2.28.10")
}
