package com.yg.comboreader

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.combo.core.component.activity.BaseHostActivity
import com.combo.core.runtime.PluginManager
import com.combo.core.utils.installPluginsFromAssetsForDebug
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.ScreenRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * 宿主 Activity 只做三件事：
 * 1. 等框架就绪、把内置插件装上、把启用的插件加载起来；
 * 2. 看有没有界面插件注册上来；
 * 3. 有就交给它画，没有就显示空壳占位。
 *
 * 这里没有任何页面代码 —— 界面本身也是插件。
 */
class MainActivity : BaseHostActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 不是被插件代理启动的，才是宿主自己的界面
        if (super.pluginActivity == null) {
            enableEdgeToEdge()
            setContent {
                // 插件资源是异步合并进来的，资源就绪后重建一次界面
                val resources by PluginManager.resourcesManager.mResourcesFlow.collectAsState()
                key(resources) {
                    HostShell()
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun HostShell() {
    val context = LocalContext.current
    var booted by remember { mutableStateOf(false) }
    var bootLog by remember { mutableStateOf("框架启动中…") }
    val screens by ScreenRegistry.flow.collectAsState()

    LaunchedEffect(Unit) {
        if (booted) return@LaunchedEffect
        PluginManager.awaitInitialization()
        if (BuildConfig.DEBUG) {
            bootLog = "部署内置插件…"
            val results = withContext(Dispatchers.IO) {
                runCatching { context.applicationContext.installPluginsFromAssetsForDebug("debug_plugins") }
                    .getOrElse {
                        Timber.e(it, "内置插件部署失败")
                        emptyList()
                    }
            }
            bootLog = "内置插件部署：${results.size} 个"
        }
        PluginManager.loadEnabledPlugins()
        booted = true
        Timber.i("框架就绪，界面插件 ${screens.size} 个")
    }

    val primary = remember(screens) { screens.maxByOrNull { it.priority } }

    if (primary == null) {
        ShellPlaceholder(bootLog)
    } else {
        primary.Screen(
            HostUiContext(appContext = context.applicationContext, hostVersion = BuildConfig.VERSION_NAME),
        )
    }
}

/** 空壳占位：没有界面插件时就长这样 */
@androidx.compose.runtime.Composable
private fun ShellPlaceholder(log: String) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "ComboReader 框架",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "没有界面插件，宿主只剩框架。",
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CircularProgressIndicator(modifier = Modifier.padding(top = 20.dp))
                Text(
                    text = log,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(top = 16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}