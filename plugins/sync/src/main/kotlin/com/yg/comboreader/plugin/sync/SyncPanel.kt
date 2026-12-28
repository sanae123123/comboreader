package com.yg.comboreader.plugin.sync

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.PageScaffold
import com.yg.comboreader.ui.api.PageTopBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 设置首页里的「书架同步」面板：同步状态、备份目标列表和当前目标的编辑表单。 */
@Composable
internal fun SyncPanel(host: HostUiContext, engine: SyncEngine, onBack: () -> Unit) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var config by remember { mutableStateOf(SyncConfigStore.load(context)) }
    var notificationPermitted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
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
            runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        } else {
            engine.syncNow()
        }
    }
    var selectedId by remember { mutableStateOf(config.targets.firstOrNull()?.id) }
    val status by engine.status.collectAsState()
    val testing by engine.testing.collectAsState()
    var pendingDeleteId by remember { mutableStateOf<String?>(null) }
    var scrollToEditor by remember { mutableStateOf(false) }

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

    // 新加的目标在列表底部，编辑卡片紧跟在后面；顺手滚过去，免得还要自己往下翻
    LaunchedEffect(config.targets.size, scrollToEditor) {
        if (scrollToEditor && config.targets.isNotEmpty()) {
            listState.animateScrollToItem(3 + config.targets.size)
            scrollToEditor = false
        }
    }

    // 读当前选中目标的 id 再改，避免连续输入时用到上一层组合里的旧字段值
    val updateTarget: ((SyncTarget) -> SyncTarget) -> Unit = { transform ->
        val id = selectedId ?: config.targets.firstOrNull()?.id
        if (id != null) {
            persist(config.copy(targets = config.targets.map { if (it.id == id) transform(it) else it }))
            engine.invalidateTest(id)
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
        scrollToEditor = true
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "sync-status") {
                SyncStatusCard(
                    status = status,
                    testing = testing,
                    autoSync = config.autoSync,
                    notificationPermitted = notificationPermitted,
                    onSync = startSync,
                    onTest = { engine.testConnection() },
                    onAutoSyncChange = { persist(config.copy(autoSync = it)) },
                    onRequestNotification = {
                        runCatching {
                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                )
            }

            item(key = "targets-header") {
                SectionHeader(title = "备份目标", detail = if (config.targets.isEmpty()) "尚未添加" else "${config.targets.size} 个")
            }

            if (config.targets.isEmpty()) {
                item(key = "targets-empty") { EmptyTargetsCard(onAdd = addTarget) }
            } else {
                itemsIndexed(config.targets, key = { _, target -> target.id }) { index, target ->
                    TargetCard(
                        target = target,
                        index = index,
                        selected = target.id == selected?.id,
                        result = testing.results[target.id],
                        onClick = { selectedId = target.id },
                    )
                }
                item(key = "add-target") { AddTargetButton(onClick = addTarget) }
                selected?.let { target ->
                    item(key = "target-editor-${target.id}") {
                        TargetEditor(
                            target = target,
                            onUpdate = updateTarget,
                            onDelete = { pendingDeleteId = target.id },
                        )
                    }
                }
            }

            item(key = "sync-tips") { SyncTipsCard() }
        }
    }

    val deleteTarget = pendingDeleteId?.let { id -> config.targets.firstOrNull { it.id == id } }
    if (deleteTarget != null) {
        val deleteIndex = config.targets.indexOf(deleteTarget)
        AlertDialog(
            onDismissRequest = { pendingDeleteId = null },
            title = { Text("删除这个目标？") },
            text = {
                Text("会从本机移除「${deleteTarget.displayLabel(deleteIndex)}」的地址、账号和密码，云端文件不受影响。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val remaining = config.targets.filterNot { it.id == deleteTarget.id }
                        persist(config.copy(targets = remaining))
                        if (selectedId == deleteTarget.id) {
                            selectedId = remaining.firstOrNull()?.id
                        }
                        pendingDeleteId = null
                    },
                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteId = null }) { Text("取消") }
            },
        )
    }
}

/* ───────────────────────── 同步状态 ───────────────────────── */

@Composable
private fun SyncStatusCard(
    status: SyncStatus,
    testing: SyncTestingState,
    autoSync: Boolean,
    notificationPermitted: Boolean,
    onSync: () -> Unit,
    onTest: () -> Unit,
    onAutoSyncChange: (Boolean) -> Unit,
    onRequestNotification: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val running = status is SyncStatus.Running
    val failed = status is SyncStatus.Error
    val done = status as? SyncStatus.Done
    val busy = running || testing.running

    val icon = when {
        running -> Icons.Filled.Refresh
        failed -> Icons.Filled.Warning
        done != null -> Icons.Filled.Check
        else -> Icons.Filled.Info
    }
    val tint = when {
        failed -> colors.error
        running || done != null -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val title = when {
        running -> "正在同步"
        failed -> "同步失败"
        done != null -> "同步成功"
        else -> "还没同步过"
    }
    val time = when (status) {
        is SyncStatus.Done -> formatSyncTime(status.at)
        is SyncStatus.Error -> formatSyncTime(status.at)
        else -> null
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = title,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                        )
                        if (time != null) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = time,
                                fontSize = 12.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    when (status) {
                        SyncStatus.Idle -> {
                            Text(
                                text = "配置好目标后点「立即同步」",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        is SyncStatus.Running -> {
                            Text(
                                text = status.message,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        is SyncStatus.Error -> {
                            Text(
                                text = status.message,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        is SyncStatus.Done -> {
                            val message = status.message
                            Text(
                                text = message.substringBefore("；"),
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.onSurfaceVariant,
                            )
                            val skipped = message.substringAfter("；", "").takeIf { it.isNotBlank() }
                            if (skipped != null) {
                                Row(verticalAlignment = Alignment.Top) {
                                    Icon(
                                        imageVector = Icons.Filled.Warning,
                                        contentDescription = null,
                                        tint = colors.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(14.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = skipped,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (running) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (testing.running) {
                Text(
                    text = "正在测试连接…",
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                )
            } else {
                testing.error?.let { message ->
                    Text(
                        text = message,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.error,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onSync,
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (running) "同步中…" else "立即同步", fontSize = 14.sp)
                }
                OutlinedButton(
                    onClick = onTest,
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (testing.running) "测试中…" else "测试连接", fontSize = 14.sp)
                }
            }

            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "启动时自动同步",
                        fontSize = 14.sp,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "打开 App 后在后台同步一次",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
                Switch(checked = autoSync, onCheckedChange = onAutoSyncChange)
            }

            if (!notificationPermitted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "通知权限未开启，同步进度和结果不会显示在通知栏",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f),
                        color = colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = onRequestNotification) { Text("开启", fontSize = 12.sp) }
                }
            }
        }
    }
}

/* ───────────────────────── 目标列表 ───────────────────────── */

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
private fun EmptyTargetsCard(onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(colors.primary.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = "还没有备份目标",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Text(
                text = "可以添加多个 WebDAV、FTP 或 SFTP 目录。每次同步以清单最新的目标为基准，其他目标跟着更新。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Button(onClick = onAdd) { Text("添加第一个目标", fontSize = 14.sp) }
        }
    }
}

@Composable
private fun TargetCard(
    target: SyncTarget,
    index: Int,
    selected: Boolean,
    result: ConnectionTestResult?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (selected) colors.surfaceContainerHighest else colors.surfaceContainerHigh,
        border = if (selected) BorderStroke(1.dp, colors.primary.copy(alpha = 0.55f)) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProtocolBadge(target = target, selected = selected)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = target.title(index),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!target.isConfigured) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "待完善",
                            fontSize = 11.sp,
                            color = colors.error,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = targetSummary(target),
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (result != null) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        Box(
                            modifier = Modifier
                                .padding(top = 5.dp)
                                .size(6.dp)
                                .background(if (result.ok) colors.primary else colors.error, CircleShape),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = result.message,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = if (result.ok) colors.onSurfaceVariant else colors.error,
                            maxLines = if (result.ok) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = if (selected) Icons.Filled.Edit else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = if (selected) "正在编辑" else "编辑目标",
                tint = if (selected) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ProtocolBadge(target: SyncTarget, selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(44.dp)
            .background(
                color = if (selected) colors.primaryContainer else colors.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = target.badgeLabel,
            fontSize = if (target.badgeLabel.length > 3) 10.sp else 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun AddTargetButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text("添加目标", fontSize = 14.sp)
    }
}

/* ───────────────────────── 目标编辑 ───────────────────────── */

@Composable
private fun TargetEditor(
    target: SyncTarget,
    onUpdate: ((SyncTarget) -> SyncTarget) -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val protocol = target.normalizedProtocol
    var hostKeyNotice by remember(target.id) { mutableStateOf<String?>(null) }
    val fieldShape = RoundedCornerShape(14.dp)

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "目标设置",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "修改会自动保存",
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "删除目标",
                        tint = colors.error,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            OutlinedTextField(
                value = target.name,
                onValueChange = { value -> onUpdate { it.copy(name = value.take(40)) } },
                label = { Text("名称（可选）") },
                placeholder = { Text("例如 家里 NAS") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "连接方式",
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                )
                ProtocolPicker(
                    current = protocol,
                    onPick = { picked -> onUpdate { it.copy(protocol = picked, port = 0) } },
                )
            }

            if (protocol == "webdav") {
                OutlinedTextField(
                    value = target.url,
                    onValueChange = { value -> onUpdate { it.copy(url = value) } },
                    label = { Text("WebDAV 地址") },
                    placeholder = { Text("https://dav.example.com/dav/") },
                    singleLine = true,
                    shape = fieldShape,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = target.url,
                        onValueChange = { value -> onUpdate { it.copy(url = value) } },
                        label = { Text("服务器地址") },
                        placeholder = { Text("例如 192.168.1.10") },
                        singleLine = true,
                        shape = fieldShape,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = if (target.port > 0) target.port.toString() else "",
                        onValueChange = { text ->
                            val digits = text.filter { it.isDigit() }.take(5)
                            val port = digits.toIntOrNull()?.coerceIn(0, 65535) ?: 0
                            onUpdate { it.copy(port = port) }
                        },
                        label = { Text("端口") },
                        placeholder = { Text(if (protocol == "ftp") "21" else "22") },
                        singleLine = true,
                        shape = fieldShape,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(96.dp),
                    )
                }
            }

            OutlinedTextField(
                value = target.user,
                onValueChange = { value -> onUpdate { it.copy(user = value) } },
                label = { Text("账号") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = target.password,
                onValueChange = { value -> onUpdate { it.copy(password = value) } },
                label = { Text("密码 / 应用密码") },
                singleLine = true,
                shape = fieldShape,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = target.folder,
                onValueChange = { value -> onUpdate { it.copy(folder = value) } },
                label = { Text("远程目录") },
                singleLine = true,
                shape = fieldShape,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(
                text = when (protocol) {
                    "webdav" -> "远程目录建在 WebDAV 地址下面，例如 ComboReader"
                    "ftp" -> "明文 FTP，自动探测数据连接方式，断线会自动续传；远程目录可填绝对路径"
                    else -> "首次连接会记住主机密钥；远程目录可填 /home/me/books 这样的绝对路径"
                },
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.onSurfaceVariant,
            )

            if (protocol == "sftp") {
                TextButton(
                    onClick = {
                        clearTrustedSftpHostKeys(context)
                        hostKeyNotice = "已清空，下次同步会重新信任当前主机密钥"
                    },
                ) { Text("清空已信任的 SFTP 主机密钥", fontSize = 12.sp) }
                hostKeyNotice?.let { notice ->
                    Text(
                        text = notice,
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProtocolPicker(current: String, onPick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("webdav" to "WebDAV", "ftp" to "FTP", "sftp" to "SFTP").forEach { (id, label) ->
            val selected = current == id
            Surface(
                onClick = { onPick(id) },
                shape = RoundedCornerShape(12.dp),
                color = if (selected) colors.primaryContainer else colors.surfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/* ───────────────────────── 底部说明 ───────────────────────── */

@Composable
private fun SyncTipsCard() {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "同步规则",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Tip("每次选清单最新的目标做基准，合并后再补传到其他目标")
            Tip("连不上的目标自动跳过；至少一个目标完成同步，就算成功")
            Tip("书籍、封面、进度、收藏、设置和朗读断点一起同步")
            Tip("TTS API Key 和各目标密码只留在本机")
        }
    }
}

@Composable
private fun Tip(text: String) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(4.dp)
                .background(colors.primary, CircleShape),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = colors.onSurfaceVariant,
        )
    }
}

/* ───────────────────────── 小工具 ───────────────────────── */

private fun formatSyncTime(at: Long): String {
    if (at <= 0L) return "--"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(at))
}

private fun targetSummary(target: SyncTarget): String {
    if (target.url.isBlank()) {
        return if (target.user.isBlank()) "还没填写地址和账号" else "还没填写地址"
    }
    if (target.user.isBlank()) return "还没填写账号"
    val address = if (target.normalizedProtocol == "webdav") {
        target.url.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
    } else {
        val (host, port) = target.hostPort()
        if (host.isBlank()) target.url.trim() else "$host:$port"
    }
    val folder = if (target.normalizedProtocol == "webdav") target.normalizedFolder else target.remoteDir
    return "$address · $folder"
}
