package com.wbackup.webdav.ui.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wbackup.webdav.data.local.entity.BackupRecordEntity
import com.wbackup.webdav.ui.LocalViewModelFactory
import com.wbackup.webdav.ui.components.EmptyState
import com.wbackup.webdav.ui.components.StatusChip
import com.wbackup.webdav.ui.components.resultStatusStyle
import com.wbackup.webdav.ui.navigation.Routes
import com.wbackup.webdav.util.Formatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    onBack: () -> Unit,
    onNavigate: (String) -> Unit,
    viewModel: HistoryViewModel = viewModel(factory = LocalViewModelFactory.current)
) {
    val records by viewModel.records.collectAsStateWithLifecycle(initialValue = emptyList())
    var showClear by remember { mutableStateOf(false) }
    var deleteId by remember { mutableStateOf<Long?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("历史记录") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (records.isNotEmpty()) {
                        IconButton(onClick = { showClear = true }) {
                            Icon(Icons.Outlined.DeleteSweep, contentDescription = "清空记录")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors()
            )
        }
    ) { padding ->
        if (records.isEmpty()) {
            EmptyState(
                title = "暂无备份记录",
                description = "完成一次备份后，记录会显示在这里",
                modifier = Modifier.fillMaxSize().padding(padding)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(records, key = { it.id }) { record ->
                    HistoryItem(
                        record = record,
                        onClick = { onNavigate(Routes.historyDetail(record.id)) },
                        onDelete = { deleteId = record.id }
                    )
                }
            }
        }
    }

    if (showClear) {
        AlertDialog(
            onDismissRequest = { showClear = false },
            confirmButton = {
                TextButton(onClick = { showClear = false; viewModel.clearAll() }) { Text("清空") }
            },
            dismissButton = { TextButton(onClick = { showClear = false }) { Text("取消") } },
            title = { Text("清空备份记录") },
            text = { Text("将删除全部历史记录（含失败文件明细），此操作不可恢复。已上传到服务器的文件不受影响。") }
        )
    }

    deleteId?.let { id ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            confirmButton = {
                TextButton(onClick = { deleteId = null; viewModel.deleteRecord(id) }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text("取消") } },
            title = { Text("删除记录") },
            text = { Text("确定删除这条备份记录吗？") }
        )
    }
}

@Composable
private fun HistoryItem(
    record: BackupRecordEntity,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusChip(resultStatusStyle(record.status))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        Formatter.dateTime(record.startTime),
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "文件夹 ${record.folderCount} · 文件 ${record.totalFiles} · 成功 ${record.successCount} · 跳过 ${record.skippedCount} · 失败 ${record.failedCount}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "耗时 ${Formatter.duration(record.durationMs)} · 传输 ${Formatter.bytes(record.uploadedBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.Delete, contentDescription = "删除")
            }
        }
    }
}
