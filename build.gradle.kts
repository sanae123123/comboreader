import com.combo.aar2apk.tasks.ConvertAarToApkTask
import org.gradle.api.tasks.Sync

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
        module(":plugins:update")
    }

    signing {
        keystorePath.set(rootProject.file("yg.jks").absolutePath)
        keystorePassword.set("android")
        keyAlias.set("yg")
        keyPassword.set("android")
    }
}

// aar2apk 1.1.1 把每个插件转换任务的 outputDirectory 都指向同一个
// build/outputs/plugin-apks/debug 目录，并且每次构建都会先把它整个删掉。
// 这会让所有插件每次重新打包/签名，也无法命中任务缓存。
//
// 这里给每个 debug 转换任务换一个独立输出目录，再用一个 Sync 任务把它们汇总回
// 原来的打包目录：转换任务之间不再抢输出，AAR 没变的插件可以直接 UP-TO-DATE
// 或 FROM-CACHE；汇总任务负责清掉已经被移除的插件 APK。
gradle.projectsEvaluated {
    val buildDir = rootProject.layout.buildDirectory
    val debugConversions = rootProject.tasks
        .withType(ConvertAarToApkTask::class.java)
        .filter { it.buildType.get() == "debug" }

    debugConversions.forEach { task ->
        task.outputDirectory.set(buildDir.dir("outputs/plugin-apks/tasks/${task.name}"))
    }

    // 不再每次构建先删掉汇总目录；改由 Sync 任务自己处理增删。
    rootProject.tasks.matching { it.name == "cleanDEBUGPluginApksOutput" }.configureEach {
        enabled = false
    }

    val collect = rootProject.tasks.register("collectDebugPluginApks", Sync::class.java) {
        group = "Plugin APKs"
        description = "把各插件转换任务的独立输出同步到 app 打包使用的汇总目录"
        dependsOn(debugConversions)
        from(debugConversions.map { task ->
            task.outputDirectory.file("${task.pluginName.get()}-debug.apk")
        })
        into(buildDir.dir("outputs/plugin-apks/debug"))
    }

    // app 模块已经依赖 buildAllDebugPluginApks，挂到这里可以让单独跑
    // buildAllDebugPluginApks 的人也能在旧目录看到 APK。
    rootProject.tasks.named("buildAllDebugPluginApks").configure {
        dependsOn(collect)
    }
}
