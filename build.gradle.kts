plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.combolite.aar2apk)
}

// 插件模块的“出包”配置：aar -> 独立 APK，并用宿主同一把钥匙签名（ComboLite 的 Strict 校验要求同签）
aar2apk {
    modules {
        module(":plugins:patch-manager")
        module(":plugins:qwen-tp")
        module(":plugins:system-tts")
        module(":plugins:main-ui")
        module(":plugins:format-parser")
        module(":plugins:reader")
        module(":plugins:debug")
        module(":plugins:sync")
    }

    signing {
        keystorePath.set(rootProject.file("yg.jks").absolutePath)
        keystorePassword.set("android")
        keyAlias.set("yg")
        keyPassword.set("android")
    }
}
