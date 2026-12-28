package com.yg.comboreader.plugin.patchmanager

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.combo.core.api.IPluginEntryClass
import com.combo.core.model.PluginContext
import com.yg.comboreader.patch.api.PatchHost
import com.yg.comboreader.patch.api.PatchSettings
import com.yg.comboreader.patch.api.PluginPatchHooks
import com.yg.comboreader.patch.api.PluginPatchRuntime
import org.koin.core.module.Module

/**
 * 插件补丁管理插件。
 *
 * 它的 manifest 里声明了最高的 `plugin.loadPriority`，所以依赖解析器会把它排在所有
 * 普通插件前面。mixin 类直接编在插件自己的 classes.dex 里，onLoad 调 PatchHost.ensure
 * 时由宿主提取 @Mixin 类生成补丁 dex；下一次启动织入
 * `com.combo.core.runtime.lifecycle.PluginLifecycleManager`。之后每个插件实例化前，
 * 框架管理器的钩子都会回调这里注册的 Listener。
 *
 * onLoad 里还会建立「源插件 → 目标插件」的 mixin 索引；目标插件实例化前，
 * 通过 [PluginPatchRuntime.installIfNeeded] 把源插件的 @Mixin 应用到目标插件自己的
 * ClassLoader 上，冷启动即生效，不需要重启 App。
 */
class PluginEntryClass : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    private var hostApp: android.app.Application? = null

    private val loadListener = PluginPatchHooks.Listener { pluginId, apkPath, classLoader ->
        android.util.Log.i(TAG, "拦截到插件实例化前：$pluginId ($apkPath)")
        val app = hostApp ?: return@Listener
        val applied = PluginPatchRuntime.installIfNeeded(
            app = app,
            targetPluginId = pluginId,
            apkPath = apkPath,
            classLoader = classLoader,
        )
        if (applied) {
            android.util.Log.i(TAG, "已为插件应用插件间 mixin：$pluginId")
        }
    }

    override fun onLoad(context: PluginContext) {
        hostApp = context.application
        // 先挂监听，再登记自身 mixin；下一次进程启动时框架管理器就被织入了。
        PluginPatchHooks.addListener(loadListener)
        val report = PluginPatchRuntime.prepare(context.application)
        android.util.Log.i(TAG, "插件间 mixin 索引：$report")
        val mixinState = PatchHost.ensure(
            app = context.application,
            pluginId = context.pluginInfo.id,
            pluginVersion = context.pluginInfo.versionName,
            pluginVersionCode = context.pluginInfo.versionCode,
            pluginApkPath = context.pluginInfo.path,
        )
        android.util.Log.i(TAG, "已挂接框架管理器钩子；mixin 状态: $mixinState")
    }

    override fun onUnload() {
        PluginPatchHooks.removeListener(loadListener)
        hostApp = null
        android.util.Log.i(TAG, "已摘除框架管理器钩子")
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        var allowHostMismatch by remember {
            mutableStateOf(PatchSettings.allowHostMismatch(context))
        }
        Column(modifier = Modifier.padding(16.dp)) {
            Text("插件补丁管理")
            Text("最先加载；mixin 织入宿主 PluginLifecycleManager")
            Text("支持插件间 mixin：源插件优先级必须高于目标插件")
            Text("目标插件实例化前注入补丁 ClassLoader，冷启动生效")
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "宿主版本变化后继续尝试旧 mixin",
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = allowHostMismatch,
                    onCheckedChange = { checked ->
                        allowHostMismatch = checked
                        PatchSettings.setAllowHostMismatch(context, checked)
                    },
                )
            }
            Text(
                text = "逐个目标类、注入点尝试：目标类或方法不存在时只跳过对应项，不会因此停用其他插件的补丁。修改后下次启动生效。",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    private companion object {
        const val TAG = "PluginPatchManager"
    }
}
