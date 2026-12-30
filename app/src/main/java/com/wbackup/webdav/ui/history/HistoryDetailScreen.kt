package com.wbackup.webdav.ui.history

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import com.wbackup.webdav.data.local.entity.BackupFailedFileEntity
import com.wbackup.webdav.data.local.entity.BackupFolderResultEntity
import com.wbackup.webdav.data.local.entity.BackupRecordEntity
import com.wbackup.webdav.ui.LocalViewModelFactory
import com.wbackup.webdav.ui.components.InfoRow
import com.wbackup.webdav.ui.components.SectionTitle
import com.wbackup.webdav.ui.components.StatusChip
import com.wbackup.webdav.ui.components.resultStatusStyle
import com.wbackup.webdav.util.Formatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryDetailScreen(
    recordId: Long,
    onBack: () -> Unit,
    viewModel: HistoryDetailViewModel = viewModel(factory = LocalViewModelFactory.current)
) {
    val record by viewModel.record.collectAsStateWithLifecycle(initialValue = null)
    val folderResults by viewModel.folderResults.collectAsStateWithLifecycle(initialValue = emptyList())
    val failedFiles by viewModel.failedFiles.collectAsStateWithLifecycle(initialValue = emptyList())
    var showDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("备份详情") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showDelete = true }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "删除")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors()
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { record?.let { SummaryBlock(it) } }

            item { SectionTitle("各文件夹结果") }
            items(folderResults, key = { it.id }) { result ->
                FolderResultItem(result)
            }

            if (failedFiles.isNotEmpty()) {
                item { SectionTitle("失败文件（${failedFiles.size}）") }
                items(failedFiles, key = { it.id }) { failed ->
                    FailedFileItem(failed)
                }
            }
        }
    }

    if (showDelete) {
        AlertDialog(
            onDismissRequest = { showDelete = false },
            confirmButton = {
                // 等删除落库完成再返回，避免页面出栈取消协程导致删除丢失
                TextButton(onClick = { showDelete = false; viewModel.delete { onBack() } }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { showDelete = false }) { Text("取消") } },
            title = { Text("删除记录") },
            text = { Text("确定删除这条备份记录吗？") }
        )
    }
}

@Composable
private fun SummaryBlock(record: BackupRecordEntity) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(resultStatusStyle(record.status))
                Spacer(Modifier.width(10.dp))
                Text(Formatter.dateTime(record.startTime), style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(12.dp))
            InfoRow("文件夹数", "${record.folderCount}")
            InfoRow("文件总数", "${record.totalFiles}")
            InfoRow("成功 / 跳过 / 失败", "${record.successCount} / ${record.skippedCount} / ${record.failedCount}")
            InfoRow("传输大小", Formatter.bytes(record.uploadedBytes))
            InfoRow("耗时", Formatter.duration(record.durationMs))
            if (!record.errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(record.errorMessage!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun FolderResultItem(result: BackupFolderResultEntity) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(result.folderName, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                StatusChip(resultStatusStyle(result.status))
            }
            Spacer(Modifier.height(6.dp))
            Text(result.remotePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("成功 ${result.successCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("跳过 ${result.skippedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("失败 ${result.failedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("耗时 ${Formatter.duration(result.durationMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!result.errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(result.errorMessage!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun FailedFileItem(failed: BackupFailedFileEntity) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f))
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(failed.relativePath, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "${failed.folderName} · ${Formatter.bytes(failed.fileSize)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(failed.errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}
