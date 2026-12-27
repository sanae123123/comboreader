package com.yg.comboreader.plugin.sync

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.PageScaffold
import com.yg.comboreader.ui.api.PageTopBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 设置首页里的「书架同步」面板：多个备份目标的配置 + 状态 + 动作按钮。 */
@Composable
internal fun SyncPanel(host: HostUiContext, engine: SyncEngine, onBack: () -> Unit) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var config by remember { mutableStateOf(SyncConfigStore.load(context)) }
    var notificationPermitted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var pendingSync by remember { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationPermitted = granted
        if (pendingSync) {
            pendingSync = false
            engine.syncNow()
        }
    }
    val startSync: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationPermitted) {
            pendingSync = true
            runCatching { notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
        } else {
            engine.syncNow()
        }
    }
    var selectedId by remember { mutableStateOf(config.targets.firstOrNull()?.id) }
    val status by engine.status.collectAsState()
    val testing by engine.testing.collectAsState()

    val persist: (SyncConfig) -> Unit = { next ->
        config = next
        SyncConfigStore.save(context, next)
    }

    val selectedIndex = config.targets.indexOfFirst { it.id == selectedId }
        .let { if (it >= 0) it else if (config.targets.isNotEmpty()) 0 else -1 }
    val selected = config.targets.getOrNull(selectedIndex)

    // 目标被删掉 / 配置换了之后，让选中的目标始终有效
    LaunchedEffect(config.targets, selectedId) {
        if (config.targets.isNotEmpty() && config.targets.none { it.id == selectedId }) {
            selectedId = config.targets.first().id
        }
    }

    // 读当前选中目标的 id 再改，避免连续输入时用到上一层组合里的旧字段值
    val updateTarget: ((SyncTarget) -> SyncTarget) -> Unit = { transform ->
        val id = selectedId ?: config.targets.firstOrNull()?.id
        if (id != null) {
            persist(config.copy(targets = config.targets.map { if (it.id == id) transform(it) else it }))
        }
    }
    val addTarget: () -> Unit = {
        val next = SyncTarget(
            protocol = selected?.normalizedProtocol ?: "webdav",
            folder = "ComboReader",
            id = SyncConfigStore.newTargetId(),
        )
        persist(config.copy(targets = config.targets + next))
        selectedId = next.id
    }
    val removeSelected: () -> Unit = {
        val current = selected
        if (current != null) {
            val remaining = config.targets.filterNot { it.id == current.id }
            persist(config.copy(targets = remaining))
            selectedId = remaining.firstOrNull()?.id
        }
    }

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(
                title = "书架同步",
                subtitle = "WebDAV / FTP / SFTP · 书籍、进度、设置与朗读断点",
                onBack = onBack,
            )
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("备份目标", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            config.targets.forEachIndexed { index, target ->
                                FilterChip(
                                    selected = target.id == selected?.id,
                                    onClick = { selectedId = target.id },
                                    label = { Text(target.displayLabel(index)) },
                                )
                            }
                            FilterChip(
                                selected = false,
                                onClick = addTarget,
                                label = { Text("＋ 添加目标") },
                            )
                        }
                        if (config.targets.isEmpty()) {
                            Text(
                                text = "还没有备份目标，点「＋ 添加目标」开始配置。可以加多个 WebDAV / FTP / SFTP 备份。",
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            val target = selected
            if (target != null) {
                item(key = "target-form-${target.id}") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(target.displayLabel(selectedIndex), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("webdav" to "WebDAV", "ftp" to "FTP", "sftp" to "SFTP").forEach { (id, label) ->
                                    FilterChip(
                                        selected = target.normalizedProtocol == id,
                                        onClick = { updateTarget { it.copy(protocol = id, port = 0) } },
                                        label = { Text(label) },
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = target.url,
                                onValueChange = { value -> updateTarget { it.copy(url = value) } },
                                label = {
                                    Text(if (target.normalizedProtocol == "webdav") "WebDAV 地址" else "服务器地址")
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (target.normalizedProtocol != "webdav") {
                                OutlinedTextField(
                                    value = if (target.port > 0) target.port.toString() else "",
                                    onValueChange = { text ->
                                        val digits = text.filter { it.isDigit() }.take(5)
                                        val port = digits.toIntOrNull()?.coerceIn(0, 65535) ?: 0
                                        updateTarget { it.copy(port = port) }
                                    },
                                    label = { Text("端口") },
                                    placeholder = { Text(if (target.normalizedProtocol == "ftp") "21" else "22") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Text(
                                text = when (target.normalizedProtocol) {
                                    "webdav" -> "填 WebDAV 根地址，例如 https://dav.jianguoyun.com/dav/；远程目录会建在它下面。"
                                    "ftp" -> "填 FTP 主机地址（如 ftp.example.com，可带端口）；明文 FTP，自动探测数据连接方式，二进制传输，中断后自动续传。"
                                    else -> "填 SFTP 主机地址（如 sftp.example.com，可带端口）；密码登录，首次连接会记住主机密钥。"
                                },
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = target.user,
                                onValueChange = { value -> updateTarget { it.copy(user = value) } },
                                label = { Text("账号") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = target.password,
                                onValueChange = { value -> updateTarget { it.copy(password = value) } },
                                label = { Text("密码 / 应用密码") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = target.folder,
                                onValueChange = { value -> updateTarget { it.copy(folder = value) } },
                                label = { Text("远程目录") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = if (target.normalizedProtocol == "webdav") {
                                    "远程目录建在 WebDAV 地址下面，例如 ComboReader。"
                                } else {
                                    "相对登录目录（例如 ComboReader），也可以填 /home/me/books 这样的绝对路径。"
                                },
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (target.normalizedProtocol == "sftp") {
                                var hostKeyNotice by remember { mutableStateOf<String?>(null) }
                                TextButton(
                                    onClick = {
                                        clearTrustedSftpHostKeys(context)
                                        hostKeyNotice = "已清空，下次同步会重新信任当前主机密钥"
                                    },
                                ) { Text("清空已信任的 SFTP 主机密钥") }
                                hostKeyNotice?.let { notice ->
                                    Text(
                                        text = notice,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            TextButton(onClick = removeSelected) { Text("删除这个目标") }
                        }
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Switch(
                            checked = config.autoSync,
                            onCheckedChange = { persist(config.copy(autoSync = it)) },
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("应用启动时自动同步", fontSize = 13.sp)
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationPermitted) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "通知权限未开启，同步进度和结果不会显示在通知栏。",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                modifier = Modifier.weight(1f),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            TextButton(
                                onClick = {
                                    runCatching {
                                        notificationPermission.launch(
                                            android.Manifest.permission.POST_NOTIFICATIONS,
                                        )
                                    }
                                },
                            ) { Text("开启通知") }
                        }
                    }
                }
            }

            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("同步状态", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = statusText(status),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = if (status is SyncStatus.Error) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        testing?.let { message ->
                            Text(
                                text = message,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = startSync,
                        modifier = Modifier.weight(1f),
                    ) { Text("立即同步") }
                    OutlinedButton(
                        onClick = { engine.testConnection() },
                        modifier = Modifier.weight(1f),
                    ) { Text("测试连接") }
                }
            }

            item {
                Text(
                    text = "可以加多个备份目标。每次同步会先读所有目标的 shelf.json，取 updatedAt 最新的那个作为基准，和本地合并后再把缺的书 / 封面补传到其它目标；连不上的目标只记一条失败，其它目标继续。两台设备填同一套目标即可。阅读显示、朗读语速/音色和每本书的朗读断点会一起同步，TTS API Key 仍只留本机。同步时会在通知栏显示进度，大文件中断后会自动续传。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun statusText(status: SyncStatus): String = when (status) {
    SyncStatus.Idle -> "还没同步过"
    is SyncStatus.Running -> status.message
    is SyncStatus.Done -> "上次同步 ${formatSyncTime(status.at)}：${status.message}"
    is SyncStatus.Error -> "上次同步失败 ${formatSyncTime(status.at)}：${status.message}"
}

private fun formatSyncTime(at: Long): String {
    if (at <= 0L) return "--"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(at))
}
