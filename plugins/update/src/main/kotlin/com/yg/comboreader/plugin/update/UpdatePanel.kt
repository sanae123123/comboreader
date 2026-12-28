package com.yg.comboreader.plugin.update

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.combo.core.model.PluginInfo
import com.combo.core.runtime.PluginManager
import com.yg.comboreader.patch.api.PatchHost
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.PageScaffold
import com.yg.comboreader.ui.api.PageTopBar
import com.yg.comboreader.ui.api.PredictiveBackAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 已下载安装、等应用重启后生效的插件。放在进程内存里，面板关掉再开仍能看到提示；
 * 进程重启后清空。
 */
private val pendingRestartIds = mutableStateListOf<String>()

internal fun markPendingRestart(pluginId: String) {
    if (pluginId !in pendingRestartIds) pendingRestartIds.add(pluginId)
}

@Composable
internal fun UpdatePanel(host: HostUiContext, onBack: () -> Unit) {
    val context = host.appContext
    val activityContext = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember { UpdateRepository() }
    val listState = rememberLazyListState()
    val hostVersionName = remember(context) { hostVersionName(context) }
    val hostVersionCode = remember(context) { hostVersionCode(context) }

    var installed by remember { mutableStateOf(emptyList<PluginInfo>()) }
    var release by remember { mutableStateOf<RemoteRelease?>(null) }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var checkedAt by remember { mutableLongStateOf(0L) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeIsError by remember { mutableStateOf(false) }
    var busyPluginId by remember { mutableStateOf<String?>(null) }
    var busyHost by remember { mutableStateOf(false) }
    var hostNotice by remember { mutableStateOf<String?>(null) }
    var hostNoticeIsError by remember { mutableStateOf(false) }
    var showRestartDialog by remember { mutableStateOf(false) }

    fun refreshInstalled() {
        installed = runCatching { PluginManager.getAllInstallPlugins() }.getOrDefault(emptyList())
    }

    fun report(text: String, isError: Boolean) {
        notice = text
        noticeIsError = isError
    }

    fun checkForUpdates() {
        if (checking) return
        scope.launch {
            checking = true
            error = null
            notice = null
            release = null
            refreshInstalled()
            try {
                release = repository.fetchLatestRelease()
                checkedAt = System.currentTimeMillis()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                error = t.message ?: "检查更新失败"
            } finally {
                checking = false
            }
        }
    }

    fun installPlugin(remote: RemotePlugin, tag: String) {
        if (busyPluginId != null || busyHost) return
        scope.launch {
            busyPluginId = remote.id
            notice = null
            try {
                when (val outcome = installPluginUpdate(context, remote, tag, repository)) {
                    is PluginInstallOutcome.Installed -> {
                        markPendingRestart(remote.id)
                        refreshInstalled()
                        report(outcome.message, isError = false)
                    }

                    is PluginInstallOutcome.Failed -> report(outcome.message, isError = true)
                }
            } finally {
                busyPluginId = null
            }
        }
    }

    fun installHost(remoteHost: RemoteHost) {
        if (busyHost || busyPluginId != null) return
        scope.launch {
            busyHost = true
            hostNotice = null
            try {
                when (val outcome = installHostUpdate(context, remoteHost, repository)) {
                    is HostInstallOutcome.InstallerOpened -> {
                        hostNotice = outcome.message
                        hostNoticeIsError = false
                    }

                    HostInstallOutcome.NeedsPermission -> {
                        hostNotice = "先允许 ComboReader 安装未知应用，回来后再点一次下载"
                        hostNoticeIsError = false
                        openUnknownSourcesSettings(context)
                    }

                    is HostInstallOutcome.Failed -> {
                        hostNotice = outcome.message
                        hostNoticeIsError = true
                    }
                }
            } finally {
                busyHost = false
            }
        }
    }

    fun openExternal(url: String) {
        if (url.isBlank()) return
        runCatching {
            activityContext.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            report("打不开浏览器：${it.message ?: "没有可用的浏览器"}", isError = true)
        }
    }

    LaunchedEffect(Unit) {
        refreshInstalled()
        checkForUpdates()
    }

    val localById = installed.associateBy { it.id }
    val plugins = release?.plugins.orEmpty()
    val hostUpdate = release?.host?.let { it.versionCode > hostVersionCode } == true
    val actionablePlugins = plugins.count { remote ->
        val local = localById[remote.id]
        remote.id !in pendingRestartIds && (local == null || remote.versionCode > local.versionCode)
    }
    val totalUpdates = actionablePlugins + if (hostUpdate) 1 else 0
    val manifestIncomplete = release != null && release?.host == null
    val remoteIds = plugins.map { it.id }.toSet()
    val extraInstalled = if (release == null) emptyList() else installed.filter { it.id !in remoteIds }

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(
                title = "检查更新",
                subtitle = "GitHub Release · 宿主和插件分开更新",
                onBack = onBack,
                actionLabel = if (checking) "检查中" else "检查",
                actionEnabled = !checking,
                onAction = { checkForUpdates() },
            )
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "update-status") {
                UpdateStatusCard(
                    checking = checking,
                    error = error,
                    release = release,
                    totalUpdates = totalUpdates,
                    pendingRestartCount = pendingRestartIds.size,
                    manifestIncomplete = manifestIncomplete,
                    checkedAt = checkedAt,
                    notice = notice,
                    noticeIsError = noticeIsError,
                )
            }

            if (pendingRestartIds.isNotEmpty()) {
                item(key = "restart-needed") {
                    RestartNeededCard(
                        count = pendingRestartIds.size,
                        onRestart = { showRestartDialog = true },
                    )
                }
            }

            item(key = "host") {
                HostCard(
                    currentVersionName = hostVersionName,
                    currentVersionCode = hostVersionCode,
                    remoteHost = release?.host,
                    hasRelease = release != null,
                    releaseTag = release?.tag,
                    pageUrl = release?.pageUrl.orEmpty(),
                    busy = busyHost,
                    enabled = !busyHost && busyPluginId == null,
                    notice = hostNotice,
                    noticeIsError = hostNoticeIsError,
                    onInstall = { release?.host?.let(::installHost) },
                    onOpenRelease = { openExternal(release?.pageUrl.orEmpty()) },
                )
            }

            if (release != null) {
                item(key = "plugins-header") {
                    SectionHeader(
                        title = "插件",
                        detail = when {
                            plugins.isEmpty() -> "本次 Release 没有插件"
                            actionablePlugins > 0 -> "${plugins.size} 个 · $actionablePlugins 个可更新"
                            else -> "${plugins.size} 个 · 已是最新"
                        },
                    )
                }

                if (plugins.isEmpty()) {
                    item(key = "plugins-empty") {
                        HintCard("这个 Release 没有发布任何插件。")
                    }
                } else {
                    val sorted = plugins.sortedBy { remote ->
                        val local = localById[remote.id]
                        when {
                            remote.id in pendingRestartIds -> 1
                            local == null || remote.versionCode > local.versionCode -> 0
                            else -> 2
                        }
                    }
                    items(sorted, key = { it.id }) { remote ->
                        PluginCard(
                            remote = remote,
                            local = localById[remote.id],
                            pendingRestart = remote.id in pendingRestartIds,
                            busy = busyPluginId == remote.id,
                            enabled = busyPluginId == null && !busyHost,
                            onInstall = { installPlugin(remote, release?.tag.orEmpty()) },
                        )
                    }
                }

                if (extraInstalled.isNotEmpty()) {
                    item(key = "extra-header") {
                        SectionHeader(
                            title = "其他已安装插件",
                            detail = "${extraInstalled.size} 个 · 本次 Release 未包含",
                        )
                    }
                    item(key = "extra-list") {
                        HintCard(
                            extraInstalled.joinToString("\n") { info ->
                                "· ${info.name}  v${info.versionName}（${info.id}）"
                            }
                        )
                    }
                }

                if (release?.notes?.isNotBlank() == true) {
                    item(key = "release-notes") {
                        ReleaseNotesCard(
                            tag = release?.tag.orEmpty(),
                            notes = release?.notes.orEmpty(),
                            pageUrl = release?.pageUrl.orEmpty(),
                            onOpenRelease = { openExternal(release?.pageUrl.orEmpty()) },
                        )
                    }
                }
            }
        }
    }

    if (showRestartDialog) {
        PredictiveBackAlertDialog(
            onDismissRequest = { showRestartDialog = false },
            title = { Text("立即重启应用？") },
            text = {
                Text(
                    "已更新的插件需要重启应用后才会加载新版本。不重启的话，现在仍在使用旧版本。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRestartDialog = false
                        val app = context.applicationContext as? Application
                        if (app != null) {
                            PatchHost.relaunch(app)
                        } else {
                            report("无法读取应用进程，请手动重启应用", isError = true)
                        }
                    },
                ) { Text("立即重启") }
            },
            dismissButton = {
                TextButton(onClick = { showRestartDialog = false }) { Text("稍后") }
            },
        )
    }
}

@Composable
private fun UpdateStatusCard(
    checking: Boolean,
    error: String?,
    release: RemoteRelease?,
    totalUpdates: Int,
    pendingRestartCount: Int,
    manifestIncomplete: Boolean,
    checkedAt: Long,
    notice: String?,
    noticeIsError: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val icon = when {
        checking -> Icons.Filled.Refresh
        error != null -> Icons.Filled.Warning
        release != null && totalUpdates == 0 && pendingRestartCount == 0 && !manifestIncomplete ->
            Icons.Filled.Check
        else -> Icons.Filled.Info
    }
    val tint = when {
        error != null -> colors.error
        checking || (release != null && totalUpdates > 0) -> colors.primary
        release != null -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val title = when {
        checking -> "正在检查更新"
        error != null -> "检查失败"
        release == null -> "还没检查"
        totalUpdates > 0 -> "发现 $totalUpdates 项可更新"
        pendingRestartCount > 0 -> "有 $pendingRestartCount 个插件待重启"
        manifestIncomplete -> "更新清单不完整"
        else -> "全部已是最新"
    }
    val detail = when {
        checking -> "正在读取 GitHub 最新 Release…"
        error != null -> error
        release != null -> buildString {
            append("最新 Release：${release.tag}")
            if (release.publishedAt.isNotBlank()) {
                append(" · ${release.publishedAt.take(10)}")
            }
            if (checkedAt > 0L) {
                append(" · ${formatClock(checkedAt)} 检查")
            }
        }
        else -> "点右上角「检查」读取 GitHub 最新 Release；只需要更新某个插件时，不会下载宿主大包。"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(tint.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Text(
                        text = detail,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 2.dp),
                        color = if (error != null) colors.error else colors.onSurfaceVariant,
                    )
                }
            }

            if (checking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            notice?.let { message ->
                Text(
                    text = message,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = if (noticeIsError) colors.error else colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RestartNeededCard(count: Int, onRestart: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.primaryContainer),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = colors.onPrimaryContainer,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$count 个插件已更新",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onPrimaryContainer,
                )
                Text(
                    text = "重启应用后加载新版本",
                    fontSize = 11.sp,
                    color = colors.onPrimaryContainer.copy(alpha = 0.8f),
                )
            }
            Button(onClick = onRestart) { Text("立即重启", fontSize = 13.sp) }
        }
    }
}

@Composable
private fun SectionHeader(title: String, detail: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onBackground,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = detail,
            fontSize = 11.sp,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun HostCard(
    currentVersionName: String,
    currentVersionCode: Long,
    remoteHost: RemoteHost?,
    hasRelease: Boolean,
    releaseTag: String?,
    pageUrl: String,
    busy: Boolean,
    enabled: Boolean,
    notice: String?,
    noticeIsError: Boolean,
    onInstall: () -> Unit,
    onOpenRelease: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hasUpdate = remoteHost != null && remoteHost.versionCode > currentVersionCode
    val localNewer = remoteHost != null && remoteHost.versionCode in 1L until currentVersionCode
    val missingAsset = hasUpdate && (remoteHost?.downloadUrl.isNullOrBlank() || remoteHost?.sha256.isNullOrBlank())
    val statusLabel = when {
        !hasRelease -> "待检查"
        remoteHost == null -> "清单缺失"
        hasUpdate -> "有新版本"
        localNewer -> "本地较新"
        else -> "已是最新"
    }
    val statusColor = when {
        missingAsset || remoteHost == null && hasRelease -> colors.error
        hasUpdate -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val detail = when {
        !hasRelease -> "宿主新版本和插件更新是分开的；插件可以只下载自己那一个 APK。"
        remoteHost == null -> "本次 Release 的 plugin-updates.json 里没有宿主信息。"
        hasUpdate -> buildString {
            append("最新 v${remoteHost.versionName.ifBlank { "?" }} (#${remoteHost.versionCode})")
            if (remoteHost.size > 0L) append(" · ${formatSize(remoteHost.size)}")
            append(" · 安装后会替换宿主并重启")
        }
        localNewer -> "本地宿主比最新 Release 新，不需要降级。"
        else -> "当前已经是最新版本。"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(colors.primary.copy(alpha = 0.12f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "宿",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "宿主",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "当前 v${currentVersionName.ifBlank { "?" }} (#$currentVersionCode)" +
                            if (releaseTag != null) " · 发布 ${releaseTag}" else "",
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 2.dp),
                        color = colors.onSurfaceVariant,
                    )
                }
                Text(
                    text = statusLabel,
                    fontSize = 11.sp,
                    color = statusColor,
                )
            }

            Text(
                text = detail,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = if (remoteHost == null && hasRelease) colors.error else colors.onSurfaceVariant,
            )

            if (missingAsset) {
                Text(
                    text = "本次 Release 缺少宿主 APK 或 SHA-256，无法自动更新。",
                    fontSize = 12.sp,
                    color = colors.error,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasUpdate) {
                    Button(
                        onClick = onInstall,
                        enabled = enabled && !missingAsset,
                    ) {
                        Text(if (busy) "下载中…" else "下载并安装", fontSize = 13.sp)
                    }
                }
                if (pageUrl.isNotBlank()) {
                    TextButton(onClick = onOpenRelease) {
                        Text(if (hasUpdate) "Release 页面" else "查看 Release", fontSize = 13.sp)
                    }
                }
            }

            notice?.let { message ->
                Text(
                    text = message,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = if (noticeIsError) colors.error else colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PluginCard(
    remote: RemotePlugin,
    local: PluginInfo?,
    pendingRestart: Boolean,
    busy: Boolean,
    enabled: Boolean,
    onInstall: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val needsInstall = local == null
    val needsUpdate = local != null && remote.versionCode > local.versionCode
    val actionable = (needsInstall || needsUpdate) && !pendingRestart
    val localNewer = local != null && remote.versionCode in 1L until local.versionCode
    val missingAsset = actionable && (remote.downloadUrl.isBlank() || remote.sha256.isBlank())
    val versionLine = when {
        pendingRestart -> "已更新到 v${remote.versionName.ifBlank { "?" }}，重启后生效"
        needsInstall -> "未安装 · 发布 v${remote.versionName.ifBlank { "?" }} (#${remote.versionCode})" +
            if (remote.size > 0L) " · ${formatSize(remote.size)}" else ""
        needsUpdate -> "v${local.versionName} → v${remote.versionName.ifBlank { "?" }} (#${remote.versionCode})" +
            if (remote.size > 0L) " · ${formatSize(remote.size)}" else ""
        localNewer -> "本地 v${local.versionName} · 发布 v${remote.versionName}"
        else -> "v${local?.versionName.orEmpty()} · 已是最新"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (actionable) colors.surfaceContainerHighest else colors.surfaceContainerHigh
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            color = if (actionable) colors.primaryContainer else colors.surfaceVariant,
                            shape = RoundedCornerShape(14.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = remote.name.take(1).ifEmpty { "插" },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (actionable) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = remote.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = remote.id,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(top = 1.dp),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Text(
                text = versionLine,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = if (missingAsset) colors.error else colors.onSurfaceVariant,
            )

            if (missingAsset) {
                Text(
                    text = "本次 Release 没有提供这个插件的 APK 或 SHA-256，无法单独更新。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = colors.error,
                )
            }

            when {
                pendingRestart -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "已安装，重启应用后生效",
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                actionable -> {
                    Button(
                        onClick = onInstall,
                        enabled = enabled && !missingAsset,
                    ) {
                        Text(
                            text = when {
                                busy -> "下载中…"
                                needsInstall -> "安装"
                                else -> "更新插件"
                            },
                            fontSize = 13.sp,
                        )
                    }
                }

                else -> {
                    Text(
                        text = if (localNewer) "本地版本较新，不用更新" else "已是最新",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }

            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun ReleaseNotesCard(
    tag: String,
    notes: String,
    pageUrl: String,
    onOpenRelease: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember(tag) { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Release 说明",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = tag,
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                )
            }
            Text(
                text = notes,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 7,
                overflow = TextOverflow.Ellipsis,
            )
            Row {
                if (notes.length > 260 || notes.lines().size > 7) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "收起" else "展开全文", fontSize = 12.sp)
                    }
                }
                if (pageUrl.isNotBlank()) {
                    TextButton(onClick = onOpenRelease) {
                        Text("在浏览器里查看 Release", fontSize = 12.sp)
                    }
                }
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
            lineHeight = 18.sp,
            modifier = Modifier.padding(14.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun formatClock(timestamp: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
