package com.yg.comboreader

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.combo.core.component.activity.BaseHostActivity
import com.combo.core.runtime.PluginManager
import com.yg.comboreader.capability.api.PluginCapabilityManager
import com.yg.comboreader.patch.api.PatchHost
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.ScreenRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import timber.log.Timber

private const val DEBUG_PLUGIN_ID = "com.yg.comboreader.plugin.debug"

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
                // 全应用的 Material3 主题只在这里提供一次：插件界面、设置入口、弹窗都在它下面，
                // Modifier.clickable 之类的交互才能拿到 Material 的 ripple，而不是 foundation 的兜底指示。
                MaterialTheme {
                    // 插件资源是异步合并进来的，资源就绪后重建一次界面
                    val resources by PluginManager.resourcesManager.mResourcesFlow.collectAsState()
                    key(resources) {
                        HostShell()
                    }
                }
            }
        }
    }
}

@Composable
private fun HostShell() {
    val context = LocalContext.current
    var booted by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    var bootLog by remember { mutableStateOf("框架启动中…") }
    val screens by ScreenRegistry.flow.collectAsState()

    LaunchedEffect(Unit) {
        if (booted) return@LaunchedEffect
        PluginManager.awaitInitialization()
        if (BuildConfig.DEBUG) {
            bootLog = "同步内置插件…"
            val installedBefore = withContext(Dispatchers.IO) {
                runCatching { PluginManager.getAllInstallPlugins() }.getOrDefault(emptyList())
            }
            // 只装未安装的，或者 assets 里 APK 内容已经变了的；内容相同直接跳过。
            val report = BuiltInPluginSync.sync(context.applicationContext)
            // 调试插件是新增的内置插件：第一次装进来时默认不启用。
            // 之后每次启动都保留用户在插件管理页里做的启停选择。
            if (installedBefore.none { it.id == DEBUG_PLUGIN_ID } &&
                DEBUG_PLUGIN_ID in report.installed
            ) {
                val disabled = withContext(Dispatchers.IO) {
                    runCatching { PluginManager.setPluginEnabled(DEBUG_PLUGIN_ID, false) }
                        .getOrDefault(false)
                }
                if (disabled) {
                    Timber.i("调试插件已按默认配置停用")
                }
            }
            bootLog = buildString {
                append("内置插件：更新 ${report.installed.size} 个，跳过 ${report.skipped.size} 个")
                if (report.failed.isNotEmpty()) append("，失败 ${report.failed.size} 个")
            }
        }
        bootLog = "正在加载插件…"
        val capabilityReport = PluginCapabilityManager.loadEnabled(context.applicationContext)
        Timber.i("能力依赖加载：新装入 ${capabilityReport.loaded}，未加载 ${capabilityReport.blocked}")

        if (PatchHost.isRelaunchPending()) {
            // 冷启动加载结束，但插件 mixin 要重启进程才能生效：提示后切到重启界面。
            restarting = true
            bootLog = "补丁已登记，正在重启…"
            Toast.makeText(
                context.applicationContext,
                "插件补丁已更新，正在重启应用",
                Toast.LENGTH_SHORT,
            ).show()
            Timber.i("检测到待应用的插件补丁，提示并重启")
            delay(160)
            PatchHost.flushRelaunch(context.applicationContext)
            return@LaunchedEffect
        }

        booted = true
        Timber.i("框架就绪，界面插件 ${screens.size} 个")
    }

    val primary = remember(screens) { screens.maxByOrNull { it.priority } }

    when {
        // 加载阶段不能把插件界面先闪出来；需要重启时也只展示重启界面。
        !booted || restarting -> BootScreen(status = bootLog, restarting = restarting)
        primary == null -> ShellPlaceholder(bootLog)
        else -> primary.Screen(
            HostUiContext(appContext = context.applicationContext, hostVersion = BuildConfig.VERSION_NAME),
        )
    }
}

/** 冷启动 / 重启时的等待界面。 */
@Composable
private fun BootScreen(status: String, restarting: Boolean) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFFF7F9FF), Color(0xFFE7EDFF)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .shadow(14.dp, RoundedCornerShape(24.dp), clip = false)
                    .background(Color.White, RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.mipmap.ic_icon),
                    contentDescription = null,
                    modifier = Modifier.size(60.dp),
                )
            }
            Spacer(Modifier.height(28.dp))
            Text(
                text = "ComboReader",
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF101828),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (restarting) "正在重启以应用插件补丁" else "正在启动，加载插件中",
                fontSize = 14.sp,
                color = Color(0xFF667085),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(26.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                color = Color(0xFF3B5BFE),
                strokeWidth = 2.5.dp,
            )
            if (status.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = status,
                    fontSize = 11.sp,
                    color = Color(0xFF98A2B3),
                    textAlign = TextAlign.Center,
                )
            }
        }

        Text(
            text = "ComboLite · 插件化阅读器",
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = Color(0xFF98A2B3),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        )
    }
}

/** 空壳占位：没有界面插件时就长这样 */
@Composable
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
