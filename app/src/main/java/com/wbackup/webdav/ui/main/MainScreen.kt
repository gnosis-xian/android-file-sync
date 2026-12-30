package com.wbackup.webdav.ui.main

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wbackup.webdav.data.local.entity.BackupFolderEntity
import com.wbackup.webdav.data.prefs.ServerConfig
import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.ui.LocalViewModelFactory
import com.wbackup.webdav.ui.components.EmptyState
import com.wbackup.webdav.ui.components.InfoRow
import com.wbackup.webdav.ui.components.StatusChip
import com.wbackup.webdav.ui.components.resultStatusStyle
import com.wbackup.webdav.ui.navigation.Routes
import com.wbackup.webdav.util.Formatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    onNavigate: (String) -> Unit,
    viewModel: MainViewModel = viewModel(factory = LocalViewModelFactory.current)
) {
    val folders by viewModel.folders.collectAsStateWithLifecycle(initialValue = emptyList())
    val serverConfig by viewModel.serverConfig.collectAsStateWithLifecycle(initialValue = ServerConfig())
    val engineState by viewModel.engineState.collectAsStateWithLifecycle(initialValue = viewModel.engineState.value)
    val crashLog by viewModel.crashLog.collectAsStateWithLifecycle()
    val running = engineState.isActive

    val selectedCount = folders.count { it.selected }
    var showCrashLog by remember { mutableStateOf(false) }

    // 有崩溃记录时才出现的入口：点开即可查看/复制完整堆栈（详见 CrashLog）
    if (showCrashLog && crashLog != null) {
        CrashLogDialog(
            content = crashLog!!,
            onDismiss = { showCrashLog = false },
            onClear = { viewModel.clearCrashLog(); showCrashLog = false }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("WebDAV 备份") },
                actions = {
                    if (crashLog != null) {
                        IconButton(onClick = { showCrashLog = true }) {
                            Icon(Icons.Outlined.BugReport, contentDescription = "崩溃日志")
                        }
                    }
                    IconButton(onClick = { onNavigate(Routes.HISTORY) }) {
                        Icon(Icons.Outlined.History, contentDescription = "历史记录")
                    }
                    IconButton(onClick = { onNavigate(Routes.AUTO_BACKUP) }) {
                        Icon(Icons.Outlined.Schedule, contentDescription = "自动备份")
                    }
                    IconButton(onClick = { onNavigate(Routes.SERVER_CONFIG) }) {
                        Icon(Icons.Outlined.Cloud, contentDescription = "服务器配置")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { onNavigate(Routes.folderEdit(-1L)) }) {
                Icon(Icons.Filled.Add, contentDescription = "添加文件夹")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            ServerStatusCard(
                configured = serverConfig.isConfigured,
                internalUrl = serverConfig.internalUrl,
                externalUrl = serverConfig.externalUrl,
                onClick = { onNavigate(Routes.SERVER_CONFIG) }
            )

            if (running) {
                RunningBanner(onOpenProgress = { onNavigate(Routes.PROGRESS) })
            }

            if (folders.isEmpty()) {
                EmptyState(
                    title = "还没有备份文件夹",
                    description = "点击下方 + 按钮，添加要备份的本地文件夹",
                    modifier = Modifier.weight(1f)
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "已选择 $selectedCount / ${folders.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { viewModel.setAllSelected(true) }) { Text("全选") }
                    TextButton(onClick = { viewModel.setAllSelected(false) }) { Text("全不选") }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(folders, key = { it.id }) { folder ->
                        val index = folders.indexOf(folder)
                        FolderListItem(
                            folder = folder,
                            canMoveUp = index > 0,
                            canMoveDown = index < folders.lastIndex,
                            onToggleSelected = { viewModel.toggleSelected(folder.id, it) },
                            onMove = { up -> viewModel.move(folder.id, up) },
                            onEdit = { onNavigate(Routes.folderEdit(folder.id)) },
                            onDelete = { viewModel.deleteFolder(folder) }
                        )
                    }
                }
            }

            BackupBar(
                enabled = !running && selectedCount > 0 && serverConfig.isConfigured,
                selectedCount = selectedCount,
                serverConfigured = serverConfig.isConfigured,
                onStart = {
                    val ids = folders.filter { it.selected }.map { it.id }
                    viewModel.startBackup(ids)
                    onNavigate(Routes.PROGRESS)
                }
            )
        }
    }
}

@Composable
private fun ServerStatusCard(
    configured: Boolean,
    internalUrl: String,
    externalUrl: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (configured) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (configured) Icons.Outlined.Cloud else Icons.Outlined.CloudOff,
                contentDescription = null,
                tint = if (configured) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (configured) "已配置服务器" else "尚未配置服务器",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (configured) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onErrorContainer
                )
                if (configured) {
                    Text(
                        text = when {
                            internalUrl.isNotBlank() && externalUrl.isNotBlank() ->
                                "内网：$internalUrl · 外网：$externalUrl"
                            internalUrl.isNotBlank() -> "内网：$internalUrl"
                            else -> "外网：$externalUrl"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Text(
                        text = "点击此处填写服务器地址",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun RunningBanner(onOpenProgress: () -> Unit) {
    OutlinedButton(
        onClick = onOpenProgress,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        Icon(Icons.Filled.PlayArrow, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text("备份正在进行中，点击查看进度")
    }
}

@Composable
private fun FolderListItem(
    folder: BackupFolderEntity,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggleSelected: (Boolean) -> Unit,
    onMove: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var showDelete by remember { mutableStateOf(false) }

    if (showDelete) {
        DeleteConfirmDialog(
            name = folder.displayName,
            onConfirm = { showDelete = false; onDelete() },
            onDismiss = { showDelete = false }
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = folder.selected, onCheckedChange = onToggleSelected)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp)
            ) {
                Text(folder.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    folder.localPathLabel.ifBlank { "本地文件夹" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "远端：${folder.remotePath}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusChip(resultStatusStyle(folder.lastBackupStatus))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        Formatter.relative(folder.lastBackupTime),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Row {
                    IconButton(
                        onClick = { onMove(true) },
                        enabled = canMoveUp,
                        modifier = Modifier.size(32.dp)
                    ) { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "上移", modifier = Modifier.size(18.dp)) }
                    IconButton(
                        onClick = { onMove(false) },
                        enabled = canMoveDown,
                        modifier = Modifier.size(32.dp)
                    ) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "下移", modifier = Modifier.size(18.dp)) }
                }
                Row {
                    IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Edit, contentDescription = "编辑", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { showDelete = true }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Delete, contentDescription = "删除", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteConfirmDialog(
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onConfirm) { Text("删除") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        title = { Text("删除文件夹") },
        text = { Text("确定要删除「$name」吗？已备份到服务器的文件不受影响。") }
    )
}

/**
 * 崩溃日志查看弹窗：显示最近一次未捕获异常的完整堆栈，可一键复制反馈给开发。
 * 点击弹窗外部即关闭。
 */
@Composable
private fun CrashLogDialog(
    content: String,
    onDismiss: () -> Unit,
    onClear: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("最近一次崩溃日志") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    content,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(content))
                onDismiss()
            }) { Text("复制并关闭") }
        },
        dismissButton = {
            TextButton(onClick = onClear) { Text("清空日志") }
        }
    )
}

@Composable
private fun BackupBar(
    enabled: Boolean,
    selectedCount: Int,
    serverConfigured: Boolean,
    onStart: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        if (!serverConfigured) {
            Text(
                "请先在「服务器配置」中填写 WebDAV 地址",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(8.dp))
        }
        androidx.compose.material3.Button(
            onClick = onStart,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (selectedCount > 0) "立即备份（已选 $selectedCount 个）" else "立即备份")
        }
    }
}
