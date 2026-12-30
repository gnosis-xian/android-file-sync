package com.wbackup.webdav.ui.progress

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wbackup.webdav.backup.BackupSessionState
import com.wbackup.webdav.backup.FileTransferProgress
import com.wbackup.webdav.backup.FileTransferStatus
import com.wbackup.webdav.backup.FolderProgress
import com.wbackup.webdav.backup.LogEntry
import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.domain.model.FolderRunStatus
import com.wbackup.webdav.domain.model.LogLevel
import com.wbackup.webdav.domain.model.SessionPhase
import com.wbackup.webdav.domain.model.TransferChannel
import com.wbackup.webdav.ui.LocalViewModelFactory
import com.wbackup.webdav.ui.components.StatusChip
import com.wbackup.webdav.ui.components.folderRunStatusStyle
import com.wbackup.webdav.ui.components.resultStatusStyle
import com.wbackup.webdav.ui.navigation.Routes
import com.wbackup.webdav.util.Formatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProgressScreen(
    onBack: () -> Unit,
    onNavigate: (String) -> Unit,
    viewModel: ProgressViewModel = viewModel(factory = LocalViewModelFactory.current)
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val view = LocalView.current

    // 备份过程中保持屏幕常亮（需求「四、3」）
    DisposableEffect(state.isActive) {
        view.keepScreenOn = state.isActive
        onDispose { view.keepScreenOn = false }
    }

    val handleBack = {
        if (state.phase == SessionPhase.FINISHED) viewModel.clearFinishedSession()
        onBack()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("备份进度") },
                navigationIcon = {
                    IconButton(onClick = handleBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors()
            )
        }
    ) { padding ->
        if (!state.isActive && state.phase != SessionPhase.FINISHED) {
            // 没有正在进行的备份，且不是刚结束（例如从通知误入）
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("当前没有进行中的备份", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = handleBack) { Text("返回主界面") }
                }
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { OverallCard(state) }

                // 文件传输总览：全量台账按状态分组排序，滚动分页（每页 30 条）展示
                item { FileLedgerCard(state) }

                if (state.phase == SessionPhase.FINISHED && state.summary != null) {
                    item { SummaryCard(state, onViewDetail = { onNavigate(Routes.historyDetail(state.summary!!.recordId)) }) }
                }

                // 会话在产出汇总报告之前就失败了（例如未选文件夹、连接不通）
                if (state.phase == SessionPhase.FINISHED && state.summary == null && !state.fatalError.isNullOrBlank()) {
                    item { FatalErrorCard(state.fatalError!!) }
                }

                items(state.folders, key = { it.folderId }) { folder ->
                    FolderProgressCard(folder)
                }

                item { LogCard(state.logs) }
            }

            // 底部操作栏：取消 / 返回
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (state.isActive) {
                    Button(
                        onClick = { viewModel.requestCancel() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.cancelling) "正在取消…" else "取消备份")
                    }
                } else if (state.phase == SessionPhase.FINISHED) {
                    OutlinedButton(
                        onClick = handleBack,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("返回主界面") }
                }
            }
        }
    }
}

@Composable
private fun OverallCard(state: BackupSessionState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                when (state.phase) {
                    SessionPhase.PREPARING -> "正在准备（扫描文件…）"
                    SessionPhase.RUNNING -> "正在备份"
                    SessionPhase.FINISHED -> "备份完成"
                    else -> "空闲"
                },
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { state.overallFraction },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    Formatter.percent(state.overallFraction),
                    style = MaterialTheme.typography.bodyLarge
                )
                val detail = if (state.totalFiles > 0) {
                    "${state.processedFiles}/${state.totalFiles} 个文件"
                } else "计算中…"
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "剩余 ${Formatter.eta(state.etaMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    // 与下方「文件传输总览」的「总速度」同源（引擎按节拍聚合计算的实时总速度），
                    // 避免同一屏出现两个口径不同、数值打架的「速度」
                    "速度 ${Formatter.speed(state.totalSpeedBytesPerSec)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (state.activeChannel != null) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "传输通道：${state.activeChannel!!.label}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            if (!state.currentFileName.isNullOrBlank() || !state.currentFolderName.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    buildString {
                        state.currentFolderName?.let { append("📁 $it") }
                        state.currentFileName?.let {
                            if (isNotEmpty()) append("  ")
                            append("· ${it.substringAfterLast('/')}")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun FileLedgerCard(state: BackupSessionState) {
    val ledger = state.fileLedger
    if (ledger.isEmpty()) return
    // 「上传中」行需要实时进度，从按节拍刷新的小体量 activeTransfers 里按 key 取叠加值。
    // remember 起来，避免每次重组都为整份台账重建一次 Map。
    val activeMap = remember(state.activeTransfers) { state.activeTransfers.associateBy { it.key } }
    val pageSize = 30
    var page by remember { mutableStateOf(0) }
    val totalPages = ((ledger.size + pageSize - 1) / pageSize).coerceAtLeast(1)
    // 台账条目数变化导致页数减少时，回退页码避免越界
    LaunchedEffect(totalPages) { if (page > totalPages - 1) page = (totalPages - 1).coerceAtLeast(0) }
    // 只取当前页：用 subList（O(1) 视图）而不是 drop(...).take(...)——
    // 后者每次重组都会把「剩余的全部条目」复制一遍，几万文件时每次重组就产生几百 KB 垃圾，
    // 是进度页持续掉帧、甚至 GC 卡死/闪退的直接原因。
    val pageItems = remember(ledger, page) {
        val from = (page * pageSize).coerceAtMost(ledger.size)
        val to = (from + pageSize).coerceAtMost(ledger.size)
        ledger.subList(from, to).toList()
    }

    // 各状态计数由引擎在重建台账时算好（见 BackupSessionState.ledgerCounts），
    // 界面不再对整份台账做 O(n) 分组统计
    val counts = state.ledgerCounts

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Sync, contentDescription = null,
                    modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (state.ledgerTruncated) "文件传输总览（已列出 ${ledger.size} / 共 ${state.totalFiles}）"
                    else "文件传输总览（${ledger.size}）",
                    style = MaterialTheme.typography.titleSmall
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "总速度 ${Formatter.speed(state.totalSpeedBytesPerSec)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.height(6.dp))
            // 各状态计数条（动态按状态分组）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatusCountChip("上传中", counts[FileTransferStatus.UPLOADING] ?: 0, MaterialTheme.colorScheme.primary)
                StatusCountChip("待上传", counts[FileTransferStatus.PENDING] ?: 0, MaterialTheme.colorScheme.onSurfaceVariant)
                StatusCountChip("失败", counts[FileTransferStatus.FAILED] ?: 0, MaterialTheme.colorScheme.error)
                StatusCountChip(
                    "已上传",
                    (counts[FileTransferStatus.UPLOADED] ?: 0) + (counts[FileTransferStatus.SKIPPED] ?: 0),
                    MaterialTheme.colorScheme.primary
                )
            }
            if (state.ledgerTruncated) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "文件数过多，这里只列出前 ${ledger.size} 个；其余文件照常上传，顶部进度与统计不受影响",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            // 当前页的 30 条（已按 上传中>待上传>失败>已上传>已跳过 排序）
            pageItems.forEach { item ->
                FileLedgerRow(item, activeMap[item.key])
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(6.dp))
            // 滚动分页控制
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                OutlinedButton(onClick = { if (page > 0) page-- }, enabled = page > 0) {
                    Text("上一页")
                }
                Text("第 ${page + 1} / $totalPages 页", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { if (page < totalPages - 1) page++ }, enabled = page < totalPages - 1) {
                    Text("下一页")
                }
            }
        }
    }
}

@Composable
private fun StatusCountChip(label: String, count: Int, color: androidx.compose.ui.graphics.Color) {
    Text("$label $count", style = MaterialTheme.typography.bodySmall, color = color)
}

@Composable
private fun FileLedgerRow(t: FileTransferProgress, live: FileTransferProgress?) {
    val isUploading = t.status == FileTransferStatus.UPLOADING
    val uploaded = if (isUploading) (live?.uploadedBytes ?: t.uploadedBytes) else t.uploadedBytes
    val speed = if (isUploading) (live?.speedBytesPerSec ?: 0L) else 0L
    val fraction = if (t.totalBytes <= 0L) 1f else (uploaded.toFloat() / t.totalBytes).coerceIn(0f, 1f)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusIcon(t.status)
            Spacer(Modifier.width(6.dp))
            Text(
                t.fileName.substringAfterLast('/'),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.width(8.dp))
            if (isUploading) {
                Text(Formatter.speed(speed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (t.status == FileTransferStatus.FAILED) {
                Text("失败", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            } else if (t.status == FileTransferStatus.SKIPPED) {
                Text("已跳过", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(4.dp))
        if (t.status != FileTransferStatus.PENDING) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    t.folderName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "${Formatter.bytes(uploaded)} / ${Formatter.bytes(t.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (t.status == FileTransferStatus.FAILED && !t.error.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    t.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            // 待上传：仅显示所属目录
            Text(
                t.folderName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StatusIcon(status: FileTransferStatus) {
    val (icon, tint) = when (status) {
        FileTransferStatus.UPLOADING -> Icons.Outlined.Sync to MaterialTheme.colorScheme.primary
        FileTransferStatus.PENDING -> Icons.Outlined.Schedule to MaterialTheme.colorScheme.onSurfaceVariant
        FileTransferStatus.FAILED -> Icons.Outlined.ErrorOutline to MaterialTheme.colorScheme.error
        FileTransferStatus.UPLOADED -> Icons.Outlined.CheckCircle to MaterialTheme.colorScheme.primary
        FileTransferStatus.SKIPPED -> Icons.Outlined.CheckCircle to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = tint)
}

@Composable
private fun FolderProgressCard(folder: FolderProgress) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = when (folder.status) {
                        FolderRunStatus.UPLOADING, FolderRunStatus.SCANNING -> Icons.Outlined.Sync
                        FolderRunStatus.COMPLETED -> Icons.Outlined.CheckCircle
                        FolderRunStatus.FAILED -> Icons.Outlined.ErrorOutline
                        FolderRunStatus.CANCELLED -> Icons.Outlined.ReportProblem
                        else -> Icons.Outlined.Sync
                    },
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(folder.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        folder.remotePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                StatusChip(folderRunStatusStyle(folder.status))
            }

            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { folder.fraction },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            if (folder.isFinished && (folder.successCount > 0 || folder.failedCount > 0 || folder.skippedCount > 0 || folder.totalFiles > 0)) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("成功 ${folder.successCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("跳过 ${folder.skippedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("失败 ${folder.failedCount}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("耗时 ${Formatter.duration(folder.durationMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(state: BackupSessionState, onViewDetail: () -> Unit) {
    val summary = state.summary ?: return
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(resultStatusStyle(summary.status))
                Spacer(Modifier.width(8.dp))
                Text(
                    when (summary.status) {
                        BackupResultStatus.SUCCESS -> "全部备份成功"
                        BackupResultStatus.PARTIAL -> "部分备份成功"
                        BackupResultStatus.CANCELLED -> "备份已取消"
                        else -> "备份失败"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SummaryItem("文件夹", "${summary.folderCount}")
                SummaryItem("总文件", "${summary.totalFiles}")
                SummaryItem("成功", "${summary.successCount}")
                SummaryItem("跳过", "${summary.skippedCount}")
                SummaryItem("失败", "${summary.failedCount}")
            }
            Spacer(Modifier.height(8.dp))
            Text(
                buildString {
                    append("传输 ${Formatter.bytes(summary.uploadedBytes)}")
                    // 明确标注为「平均」：这是整场会话的均值（= 已传字节 ÷ 会话耗时），
                    // 与进度页顶部那个实时速度是两个概念，分开写清楚就不会互相打架
                    val average = state.speedBytesPerSec
                    if (average > 0L) append(" · 平均 ${Formatter.speed(average)}")
                    append(" · 耗时 ${Formatter.duration(summary.durationMs)}")
                    state.activeChannel?.let { append(" · 通道 ${it.label}") }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            if (!summary.errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(summary.errorMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (summary.failedCount > 0) {
                Spacer(Modifier.height(12.dp))
                Button(onClick = onViewDetail, modifier = Modifier.fillMaxWidth()) {
                    Text("查看失败文件详情")
                }
            }
        }
    }
}

@Composable
private fun FatalErrorCard(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(
                    "备份未能完成",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}

@Composable
private fun SummaryItem(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun LogCard(logs: List<LogEntry>) {
    var expanded by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()

    // 新日志到达时滚到底部。这里刻意用瞬时 scrollToItem 而不是 animateScrollToItem：
    // 备份时日志每 100ms 就会成批到达，动画会被不停打断重来，反而造成持续掉帧；
    // 同时只在「本来就在底部附近」时跟随，避免用户向上翻看历史时被强行拉回。
    // 以最新日志 id（单调递增）而非列表 size 为触发键：日志达到 MAX_LOGS 上限后
    // size 恒定为 400，若监听 size 就不会再滚动，新日志会被挡在可视区之外。
    LaunchedEffect(logs.lastOrNull()?.id) {
        if (logs.isEmpty() || !expanded) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val atBottom = visible.isEmpty() ||
            listState.layoutInfo.totalItemsCount - (visible.last().index + 1) <= 3
        if (atBottom) listState.scrollToItem(logs.lastIndex)
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("实时日志", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起" else "展开")
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            AnimatedVisibility(expanded) {
                if (logs.isEmpty()) {
                    Text("暂无日志", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth().height(200.dp).background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            RoundedCornerShape(8.dp)
                        ).padding(8.dp)
                    ) {
                        items(logs, key = { it.id }) { entry ->
                            LogLine(entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogLine(entry: LogEntry) {
    // 时间戳一经生成就不再变化，缓存格式化结果，避免每次重组都走一遍
    // SimpleDateFormat（内部还要加锁）——日志几百行、界面每秒重组十几次时这笔开销不小。
    val clock = remember(entry.id, entry.time) { Formatter.clock(entry.time) }
    val color: Color = when (entry.level) {
        LogLevel.SUCCESS -> MaterialTheme.colorScheme.primary
        LogLevel.FAILED -> MaterialTheme.colorScheme.error
        LogLevel.SKIPPED -> Color(0xFFE07C00)
        LogLevel.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val mark = when (entry.level) {
        LogLevel.SUCCESS -> "✓"
        LogLevel.FAILED -> "✗"
        LogLevel.SKIPPED -> "↷"
        LogLevel.INFO -> "·"
    }
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(
            clock,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(6.dp))
        Text(mark, color = color, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.width(6.dp))
        if (entry.channel != null) {
            Text(
                "[${entry.channel!!.label}]",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
            Spacer(Modifier.width(4.dp))
        }
        Text(
            entry.message,
            style = MaterialTheme.typography.bodySmall,
            color = color,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
