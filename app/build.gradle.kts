import com.combo.aar2apk.PackageBuildType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.combolite.aar2apk)
}

// 补丁清单按「版本名#版本号」绑定宿主；改版本时这里和清单要一起走。
val appVersionName = "0.2.3"
val appVersionCode = 5

android {
    namespace = "com.yg.comboreader"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.yg.comboreader"
        minSdk = 24
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        manifestPlaceholders["hostPatchId"] = "$appVersionName#$appVersionCode"
        // 进程启动早期读不到 ApplicationInfo.metaData 时，用它兜底；与清单里的 hostPatchId 保持一致。
        buildConfigField("String", "HOST_PATCH_ID", "\"$appVersionName#$appVersionCode\"")
    }

    signingConfigs {
        create("app") {
            storeFile = rootProject.file("yg.jks")
            storePassword = "android"
            keyAlias = "yg"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("app")
        }
        release {
            // 开发阶段只出 dbg，release 变体在下面被整体关掉，配置留着是为了需要时一键放开
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("app")
        }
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
        buildConfig = true
    }

    packaging {
        resources {
            excludes += listOf("DebugProbesKt.bin", "kotlin-tooling-metadata.json")
        }
    }
}

// 开发阶段只构建 dbg：release 变体直接不参与构建
androidComponents {
    beforeVariants(selector().all()) { variant ->
        if (variant.buildType == "release") {
            variant.enable = false
        }
    }
}

// debug 构建时把插件 AAR 转成 APK 塞进 assets/debug_plugins，装一次宿主就自带插件
// 插件同样只用 DEBUG 变体转换，不额外跑一遍 release
packagePlugins {
    enabled.set(true)
    buildType.set(PackageBuildType.DEBUG)
    pluginsDir.set("debug_plugins")
}

dependencies {
    implementation(libs.combolite.core)
    // 运行时 DEX 级 mixin 引擎（JVM 侧写 dex 用）
    implementation("org.smali:dexlib2:2.5.2")
    implementation("com.google.guava:guava:27.1-android")
    implementation(project(":tts-api"))
    implementation(project(":ui-api"))
    implementation(project(":book-api"))
    implementation(project(":patch-api"))
    implementation(project(":capability-api"))
    implementation(project(":mixin-api"))
    implementation(project(":update-api"))
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.activity)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.timber)
    // 书架同步插件使用的 FTP / SFTP 客户端（插件里只 compileOnly 引用）
    implementation("commons-net:commons-net:3.8.0")
    implementation("com.github.mwiede:jsch:2.28.10")
}
