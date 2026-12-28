package com.yg.comboreader.plugin.mainui

import android.app.Application
import android.content.Context
import android.media.MediaPlayer
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.combo.core.model.PluginInfo
import com.combo.core.runtime.PluginManager
import com.combo.core.runtime.installer.InstallerManager
import com.yg.comboreader.capability.api.PluginActionResult
import com.yg.comboreader.capability.api.PluginCapabilityDeclaration
import com.yg.comboreader.capability.api.PluginCapabilityManager
import com.yg.comboreader.patch.api.PatchHost
import com.yg.comboreader.tts.api.TtsConfigStore
import com.yg.comboreader.tts.api.TtsEngine
import com.yg.comboreader.tts.api.TtsEngineRegistry
import com.yg.comboreader.tts.api.TtsEnv
import com.yg.comboreader.tts.api.TtsOutput
import com.yg.comboreader.tts.api.TtsRequest
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.PageScaffold
import com.yg.comboreader.ui.api.PageTopBar
import com.yg.comboreader.ui.api.PredictiveBackAlertDialog
import com.yg.comboreader.ui.api.SettingsPanelIconProvider
import com.yg.comboreader.ui.api.SettingsPanelProvider
import com.yg.comboreader.ui.api.SettingsPanelRegistry
import com.yg.comboreader.update.api.PluginUpdateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val DEMO_TEXT = "夜色沉下来，书页翻过一页。"

/** 哪个插件的 entryClass 就是这个界面自己 —— 停它会把自己停掉，只给提示不给按钮。 */
private const val OWN_ENTRY = "com.yg.comboreader.plugin.mainui.PluginEntryClass"

/** 设置里的二级页。设置首页只放分类入口，点进去才是具体内容。 */
private enum class SettingsPage(val title: String) {
    Home("设置"),
    Voice("朗读"),
    Plugins("插件管理"),
    Install("安装插件"),
    About("关于"),
}

/** 设置里真正显示的目标：内置二级页，或者插件注册的设置面板。 */
private sealed interface SettingsTarget {
    val depth: Int

    data class Page(val page: SettingsPage) : SettingsTarget {
        override val depth: Int get() = page.ordinal
    }

    data class Panel(val id: String) : SettingsTarget {
        override val depth: Int get() = SettingsPage.entries.size
    }
}

/**
 * 设置：一级页只有分类入口，每个分类进各自的二级页，返回键/返回箭头回到分类列表。
 */
@Composable
internal fun SettingsTab(
    requestPanelId: String? = null,
    onRequestHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val panels by SettingsPanelRegistry.flow.collectAsState()
    var page by rememberSaveable { mutableStateOf(SettingsPage.Home) }
    var openPanelId by rememberSaveable { mutableStateOf<String?>(null) }
    val activePanel = openPanelId?.let { id -> panels.firstOrNull { it.id == id } }
    val target = activePanel?.let { SettingsTarget.Panel(it.id) } ?: SettingsTarget.Page(page)
    val backShrink = rememberPredictiveBackShrink()
    val canGoBack = activePanel != null || page != SettingsPage.Home

    fun goBack() {
        if (activePanel != null) {
            openPanelId = null
        } else {
            page = SettingsPage.Home
        }
    }

    // 和主界面的二级页一样：手势推过来时整页跟着缩，松手才真的退，半途撒手弹回去。
    PredictiveBackHandler(enabled = canGoBack) { progress ->
        try {
            progress.collect { backShrink.snapTo(it.progress) }
            goBack()
            backShrink.settle(committed = true)
        } catch (cancelled: CancellationException) {
            backShrink.settle(committed = false)
            throw cancelled
        }
    }

    LaunchedEffect(canGoBack) {
        when {
            // 进入二级页时保证从原样开始，不带着上一次返回还没播完的缩放。
            canGoBack -> backShrink.snapTo(0f)
            backShrink.progress > 0f -> backShrink.settle(committed = true)
        }
    }

    // 插件被停掉时，它注册的设置面板会消失；这时退回设置首页。
    LaunchedEffect(openPanelId, panels) {
        if (openPanelId != null && panels.none { it.id == openPanelId }) {
            openPanelId = null
        }
    }

    // 主页的同步按钮发现没配置时，会带着面板 id 切到设置页；面板注册出来后直接打开它，
    // 然后通知调用方把请求清掉，免得离开再回来又自动弹一次。
    LaunchedEffect(requestPanelId, panels) {
        val requested = requestPanelId ?: return@LaunchedEffect
        if (panels.any { it.id == requested }) {
            page = SettingsPage.Home
            openPanelId = requested
        } else {
            page = SettingsPage.Home
            openPanelId = null
        }
        onRequestHandled()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val shrink = backShrink.progress
                scaleX = 1f - BACK_SHRINK_AMOUNT * shrink
                scaleY = 1f - BACK_SHRINK_AMOUNT * shrink
            },
    ) {
        AnimatedContent(
            targetState = target,
            transitionSpec = {
                val forward = targetState.depth >= initialState.depth
                if (forward) {
                    (slideInHorizontally(tween(220)) { it / 4 } + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(220)) { -it / 8 } + fadeOut(tween(140)))
                } else {
                    (slideInHorizontally(tween(220)) { -it / 4 } + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(220)) { it / 8 } + fadeOut(tween(140)))
                }
            },
            label = "settings-page",
        ) { destination ->
            when (destination) {
                is SettingsTarget.Page -> when (destination.page) {
                    SettingsPage.Home -> SettingsHome(
                        onOpen = { page = it },
                        panels = panels,
                        onOpenPanel = { openPanelId = it },
                    )
                    SettingsPage.Voice -> VoicePage(onBack = { goBack() })
                    SettingsPage.Plugins -> PluginPage(onBack = { goBack() })
                    SettingsPage.Install -> InstallPage(onBack = { goBack() })
                    SettingsPage.About -> AboutPage(onBack = { goBack() })
                }

                is SettingsTarget.Panel -> {
                    val panel = panels.firstOrNull { it.id == destination.id }
                    if (panel != null) {
                        val host = remember(context) {
                            HostUiContext(appContext = context.applicationContext)
                        }
                        panel.Content(host = host, onBack = { goBack() })
                    }
                }
            }
        }
    }
}

/* ───────────────────────── 一级页：分类入口 ───────────────────────── */

@Composable
private fun SettingsHome(
    onOpen: (SettingsPage) -> Unit,
    panels: List<SettingsPanelProvider>,
    onOpenPanel: (String) -> Unit,
) {
    val context = LocalContext.current
    val engines by TtsEngineRegistry.engines.collectAsState()
    val instances by PluginManager.pluginInstancesFlow.collectAsState()
    val installed = remember(instances) {
        runCatching { PluginManager.getAllInstallPlugins() }.getOrDefault(emptyList())
    }
    val listState = rememberLazyListState()

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(
                title = "设置",
                subtitle = "配置、插件、安装都分开放在各自的页面里。",
            )
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                EntryGroup {
                    EntryRow(
                        icon = Icons.Filled.PlayArrow,
                        iconTint = MaterialTheme.colorScheme.primary,
                        title = "朗读",
                        subtitle = if (engines.isEmpty()) "还没有语音引擎" else "${engines.size} 个引擎 · 音色与密钥",
                        onClick = { onOpen(SettingsPage.Voice) },
                    )
                }
            }
            item {
                EntryGroup {
                    EntryRow(
                        icon = Icons.Filled.List,
                        iconTint = MaterialTheme.colorScheme.tertiary,
                        title = "插件管理",
                        subtitle = "已安装 ${installed.size} · 运行中 ${installed.count { instances.containsKey(it.id) }} · 可单独启停",
                        onClick = { onOpen(SettingsPage.Plugins) },
                    )
                    EntryRow(
                        icon = Icons.Filled.Add,
                        iconTint = MaterialTheme.colorScheme.secondary,
                        title = "安装插件",
                        subtitle = "装插件 APK、重新加载",
                        onClick = { onOpen(SettingsPage.Install) },
                        showDivider = false,
                    )
                }
            }
            if (panels.isNotEmpty()) {
                item {
                    EntryGroup {
                        panels.forEachIndexed { index, panel ->
                            EntryRow(
                                icon = (panel as? SettingsPanelIconProvider)?.icon ?: Icons.Filled.Build,
                                iconTint = MaterialTheme.colorScheme.primary,
                                title = panel.title,
                                subtitle = panel.subtitle,
                                onClick = { onOpenPanel(panel.id) },
                                showDivider = index != panels.lastIndex,
                            )
                        }
                    }
                }
            }
            item {
                EntryGroup {
                    EntryRow(
                        icon = Icons.Filled.Info,
                        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                        title = "关于",
                        subtitle = "宿主 ${context.packageName}",
                        onClick = { onOpen(SettingsPage.About) },
                        showDivider = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryGroup(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column { content() }
    }
}

@Composable
private fun EntryRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    showDivider: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(iconTint.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(19.dp))
            }
            Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
                Text(title, fontSize = 15.sp, color = colors.onSurface)
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp),
                    color = colors.onSurfaceVariant,
                )
            }
            Icon(
                Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(20.dp),
            )
        }
        if (showDivider) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 60.dp)
                    .height(1.dp)
                    .background(colors.outlineVariant.copy(alpha = 0.4f)),
            )
        }
    }
}

/* ───────────────────────── 朗读 ───────────────────────── */

@Composable
private fun VoicePage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engines by TtsEngineRegistry.engines.collectAsState()
    val store = remember { TtsConfigStore(context) }
    val player = remember { AudioPlayer() }
    val listState = rememberLazyListState()

    DisposableEffect(Unit) { onDispose { player.stop() } }

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(
                title = "朗读",
                subtitle = "引擎由插件提供，宿主不认识任何一个",
                onBack = onBack,
            )
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (engines.isEmpty()) {
                item { HintCard("没有引擎插件。到「安装插件」里装一个 TTS 插件，装完就出现在这里。") }
            }
            items(engines, key = { it.id }) { engine ->
                EngineCard(engine = engine, store = store, player = player, scope = scope, context = context)
            }
        }
    }
}

/* ───────────────────────── 插件管理 ───────────────────────── */

@Composable
private fun PluginPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val instances by PluginManager.pluginInstancesFlow.collectAsState()
    val capState by PluginCapabilityManager.state.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    val installed = remember(instances, tick) {
        runCatching { PluginManager.getAllInstallPlugins() }.getOrDefault(emptyList())
    }
    val listState = rememberLazyListState()

    var lines by remember { mutableStateOf(listOf<String>()) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var pendingStop by remember { mutableStateOf<PluginInfo?>(null) }
    var pendingRestart by remember { mutableStateOf<PluginInfo?>(null) }

    fun append(text: String) {
        lines = (lines + text).takeLast(4)
    }

    fun start(info: PluginInfo) {
        scope.launch {
            busyId = info.id
            val message = runCatching { PluginCapabilityManager.startPlugin(context, info.id) }
                .fold(
                    onSuccess = { result ->
                        when (result) {
                            is PluginActionResult.Success -> {
                                if (PatchHost.requiresRestart(info.id)) {
                                    // 先按住自动重启，让用户自己决定现在重启还是稍后。
                                    PatchHost.cancelPendingRelaunch()
                                    pendingRestart = info
                                    "已启动 ${info.name}，等待确认是否重启"
                                } else {
                                    "已启动 ${info.name}"
                                }
                            }
                            is PluginActionResult.Blocked -> "启动被阻止：${result.reason}"
                            is PluginActionResult.Failed -> "启动失败：${result.reason}"
                        }
                    },
                    onFailure = { "启动失败：${it.message}" },
                )
            append(message)
            busyId = null
            tick++
        }
    }

    fun stop(info: PluginInfo) {
        scope.launch {
            busyId = info.id
            val message = runCatching { PluginCapabilityManager.stopPlugin(context, info.id) }
                .fold(
                    onSuccess = { result ->
                        when (result) {
                            is PluginActionResult.Success -> "已停止 ${info.name}"
                            is PluginActionResult.Blocked -> "未停止：${result.reason}"
                            is PluginActionResult.Failed -> "停止失败：${result.reason}"
                        }
                    },
                    onFailure = { "停止失败：${it.message}" },
                )
            append(message)
            busyId = null
            tick++
        }
    }

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(
                title = "插件管理",
                subtitle = "已安装 ${installed.size} · 运行中 ${installed.count { instances.containsKey(it.id) }}",
                onBack = onBack,
            )
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (installed.isEmpty()) {
                item { HintCard("宿主里还没有插件。") }
            }
            items(installed, key = { it.id }) { info ->
                PluginCard(
                    info = info,
                    running = instances.containsKey(info.id),
                    isSelf = info.entryClass == OWN_ENTRY,
                    busy = busyId == info.id,
                    declaration = capState.declarations[info.id],
                    blockedReason = if (instances.containsKey(info.id)) null else capState.blocked[info.id],
                    onStart = { start(info) },
                    onStop = { pendingStop = info },
                )
            }
            items(lines) { line ->
                Text(
                    text = line,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }

    pendingStop?.let { info ->
        val capabilityDependents = remember(info.id, capState) {
            PluginCapabilityManager.hardDependentsOf(info.id)
        }
        val frameworkDependents = remember(info.id) {
            runCatching { PluginManager.getPluginDependentsChain(info.id) }.getOrDefault(emptyList<String>())
        }
        val dependents = (capabilityDependents + frameworkDependents).distinct()
        val blockedByCapabilities = capabilityDependents.isNotEmpty()
        PredictiveBackAlertDialog(
            onDismissRequest = { pendingStop = null },
            title = { Text("停止 ${info.name}？") },
            text = {
                Text(
                    text = when {
                        blockedByCapabilities -> "这些插件需要它提供的能力，先停止它们：" +
                            capabilityDependents.joinToString("、") { id ->
                                installed.firstOrNull { it.id == id }?.name ?: id
                            }
                        dependents.isEmpty() -> "这个插件会从运行时卸载，界面里用到它的地方会立刻失效；随时可以再启动。"
                        else -> "这些插件依赖它，停掉后会跟着失效：" + dependents.joinToString("、") { it.toString() }
                    },
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingStop = null
                        stop(info)
                    },
                    enabled = !blockedByCapabilities,
                ) { Text("停止") }
            },
            dismissButton = { TextButton(onClick = { pendingStop = null }) { Text("取消") } },
        )
    }

    pendingRestart?.let { info ->
        PredictiveBackAlertDialog(
            onDismissRequest = { pendingRestart = null },
            title = { Text("立即重启应用？") },
            text = {
                Text(
                    text = "${info.name} 已加载完成，但它登记的补丁需要重启应用后才会生效。是否现在重启？",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRestart = null
                        val app = context.applicationContext as? Application
                        if (app != null) {
                            PatchHost.relaunch(app)
                        }
                    },
                ) { Text("立即重启") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestart = null }) { Text("稍后") }
            },
        )
    }
}

@Composable
private fun PluginCard(
    info: PluginInfo,
    running: Boolean,
    isSelf: Boolean,
    busy: Boolean,
    declaration: PluginCapabilityDeclaration?,
    blockedReason: String?,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(info.name, fontSize = 14.sp, color = colors.onSurface)
                    Text(
                        text = "${info.id} · v${info.versionName}",
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = 2.dp),
                        color = colors.onSurfaceVariant,
                    )
                }
                StatusPill(
                    text = when {
                        isSelf && running -> "当前界面"
                        running -> "运行中"
                        blockedReason != null -> "未加载"
                        else -> "已停止"
                    },
                    active = running,
                )
            }

            info.description?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(top = 8.dp),
                    color = colors.onSurfaceVariant,
                )
            }

            if (declaration != null) {
                val lines = buildList {
                    if (declaration.loadPriority != 0) {
                        add("加载优先级：" + declaration.loadPriority)
                    }
                    if (declaration.provides.isNotEmpty()) {
                        add("提供：" + declaration.provides.joinToString("、"))
                    }
                    if (declaration.requires.isNotEmpty()) {
                        add("需要：" + declaration.requires.joinToString("、"))
                    }
                    if (declaration.optionalRequires.isNotEmpty()) {
                        add("可选：" + declaration.optionalRequires.joinToString("、"))
                    }
                    if (declaration.mixinTargets.isNotEmpty()) {
                        add("插件 mixin 目标：" + declaration.mixinTargets.joinToString("、"))
                    }
                }
                lines.forEach { line ->
                    Text(
                        text = line,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = 4.dp),
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            if (!running && blockedReason != null) {
                Text(
                    text = "未加载：$blockedReason",
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 6.dp),
                    color = colors.error,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStart, enabled = !busy && !running) {
                    Text(if (busy && !running) "启动中…" else "启动", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = onStop,
                    enabled = !busy && running && !isSelf,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
                ) { Text(if (busy && running) "停止中…" else "停止", fontSize = 13.sp) }
            }
            if (isSelf) {
                Text(
                    text = "这是设置页所在的插件，停止会把整个界面一起卸掉，所以这里不给停。",
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 6.dp),
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, active: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .background(
                color = if (active) colors.primaryContainer else colors.surfaceContainerHighest,
                shape = RoundedCornerShape(999.dp),
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
        )
    }
}

/* ───────────────────────── 安装插件 ───────────────────────── */

@Composable
private fun InstallPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var lines by remember { mutableStateOf(listOf<String>()) }
    var busy by remember { mutableStateOf(false) }

    fun append(text: String) {
        lines = (lines + text).takeLast(6)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val tmp = File(context.cacheDir, "plugin-in-${System.currentTimeMillis()}.apk")
            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tmp.outputStream().use { input.copyTo(it) }
                    } ?: error("打不开选中的文件")
                }
            }
            copied.onFailure {
                append("安装失败：${it.message ?: "读取文件失败"}")
                busy = false
                return@launch
            }
            when (val result = PluginManager.installerManager.installPlugin(tmp, true)) {
                is InstallerManager.InstallResult.Success -> {
                    append("已安装 ${result.pluginInfo.name} ${result.pluginInfo.versionName}")
                    val installed = result.pluginInfo
                    val installedSha = runCatching {
                        File(installed.path).takeIf { it.isFile }?.let(PluginUpdateStore::sha256)
                    }.getOrNull().orEmpty()
                    // 手动装的插件也算独立更新：宿主版本没变时，别被 assets 里的旧版盖回去。
                    PluginUpdateStore.markInstalled(
                        context = context,
                        pluginId = installed.id,
                        versionCode = installed.versionCode,
                        versionName = installed.versionName,
                        sha256 = installedSha,
                    )
                    val report = PluginCapabilityManager.loadEnabled(context)
                    append(
                        "能力依赖装载：新装入 ${report.loaded.size} 个" +
                            if (report.blocked.isNotEmpty()) "；${report.blocked.size} 个未加载" else ""
                    )
                }

                is InstallerManager.InstallResult.Failure -> append("安装失败：${result.reason}")
            }
            runCatching { tmp.delete() }
            busy = false
        }
    }

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(
                title = "安装插件",
                subtitle = "装进宿主后立刻加载，同名插件会被替换",
                onBack = onBack,
            )
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "选一个插件 APK 装进来；装完不用重启，直接生效。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    picker.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
                                },
                                enabled = !busy,
                            ) { Text(if (busy) "安装中…" else "装插件 APK", fontSize = 13.sp) }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val report = PluginCapabilityManager.loadEnabled(context)
                                        append(
                                            "已按能力依赖重新加载：新装入 ${report.loaded.size} 个" +
                                                if (report.blocked.isNotEmpty()) "；${report.blocked.size} 个未加载" else ""
                                        )
                                    }
                                },
                                enabled = !busy,
                            ) { Text("重新加载", fontSize = 13.sp) }
                        }
                    }
                }
            }
            items(lines) { line ->
                Text(
                    text = line,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

/* ───────────────────────── 关于 ───────────────────────── */

@Composable
private fun AboutPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val installed = remember {
        runCatching { PluginManager.getAllInstallPlugins() }.getOrDefault(emptyList())
    }

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(title = "关于", subtitle = "宿主本身不含界面", onBack = onBack)
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("ComboReader", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            text = "宿主 ${context.packageName}",
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 3.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "界面、语音引擎、阅读器全部由插件提供，插件在运行时装载。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(top = 6.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item { SectionTitle("已装插件", "${installed.size} 个") }
            items(installed, key = { it.id }) { info ->
                Text(
                    text = "· ${info.name}  v${info.versionName}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun HintCard(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.padding(14.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/* ───────────────────────── 语音引擎卡片 ───────────────────────── */

@Composable
private fun EngineCard(
    engine: TtsEngine,
    store: TtsConfigStore,
    player: AudioPlayer,
    scope: CoroutineScope,
    context: Context,
) {
    val saved = remember(engine.id) { store.read(engine.id, engine.configFields) }
    var values by remember(engine.id) { mutableStateOf(saved) }
    var voiceId by remember(engine.id) { mutableStateOf(engine.voices.firstOrNull()?.id.orEmpty()) }
    var status by remember(engine.id) { mutableStateOf<String?>(null) }
    var busy by remember(engine.id) { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = engine.displayName,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = engine.description,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 2.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (engine.voices.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    engine.voices.forEach { voice ->
                        FilterChip(
                            selected = voiceId == voice.id,
                            onClick = { voiceId = voice.id },
                            label = { Text(voice.displayName, fontSize = 12.sp) },
                        )
                    }
                }
            }

            engine.configFields.forEach { field ->
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = values[field.key].orEmpty(),
                    onValueChange = { v ->
                        values = values + (field.key to v)
                        store.saveField(engine.id, field.key, v)
                    },
                    label = { Text(field.label, fontSize = 12.sp) },
                    placeholder = { Text(field.placeholder, fontSize = 12.sp) },
                    singleLine = true,
                    visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        scope.launch {
                            busy = true
                            val env = TtsEnv(
                                appContext = context.applicationContext,
                                config = values,
                                workDir = store.workDir(context, engine.id),
                            )
                            status = when (val out = engine.synthesize(env, TtsRequest(DEMO_TEXT, voiceId, 0))) {
                                is TtsOutput.AudioFile -> {
                                    player.playFile(out.file)
                                    "已合成 ${out.file.name}"
                                }

                                is TtsOutput.RemoteUrl -> {
                                    player.playUrl(out.url)
                                    "直链播放中"
                                }

                                is TtsOutput.Error -> "失败：${out.message}"
                            }
                            busy = false
                        }
                    },
                    enabled = !busy,
                ) { Text(if (busy) "合成中…" else "试听", fontSize = 13.sp) }
                Spacer(Modifier.padding(start = 6.dp))
                TextButton(onClick = { player.stop() }) { Text("停止", fontSize = 13.sp) }
            }

            status?.let {
                Text(
                    text = it,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 极简播放器：本地文件或直链都能放。 */
private class AudioPlayer {
    private var player: MediaPlayer? = null

    fun playFile(file: File) {
        stop()
        player = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            setOnPreparedListener { it.start() }
            prepareAsync()
        }
    }

    fun playUrl(url: String) {
        stop()
        player = MediaPlayer().apply {
            runCatching {
                setDataSource(url)
                setOnPreparedListener { it.start() }
                prepareAsync()
            }
        }
    }

    fun stop() {
        runCatching {
            player?.let { if (it.isPlaying) it.stop() }
            player?.release()
        }
        player = null
    }
}
