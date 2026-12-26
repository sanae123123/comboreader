import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.yg.comboreader.patch.api"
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
    // 补丁管理器在宿主里运行，要替换框架的 PluginClassLoader，编译期只需要框架类型。
    compileOnly(libs.combolite.core)
    // 注册时从插件 classes*.dex 提取 @Mixin 类，重新打成补丁 dex。
    implementation("org.smali:dexlib2:2.5.2")
    implementation("com.google.guava:guava:27.1-android")
}
