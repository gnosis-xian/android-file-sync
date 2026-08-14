package com.wbackup.webdav.ui.settings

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wbackup.webdav.data.prefs.AutoBackupSettings
import com.wbackup.webdav.domain.model.BackupInterval
import com.wbackup.webdav.ui.LocalViewModelFactory
import com.wbackup.webdav.ui.components.SectionTitle
import com.wbackup.webdav.ui.components.SwitchRow
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoBackupScreen(
    onBack: () -> Unit,
    viewModel: AutoBackupViewModel = viewModel(factory = LocalViewModelFactory.current)
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle(initialValue = AutoBackupSettings())
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    val interval by viewModel.interval.collectAsStateWithLifecycle()
    val wifiOnly by viewModel.wifiOnly.collectAsStateWithLifecycle()
    val chargingOnly by viewModel.chargingOnly.collectAsStateWithLifecycle()
    val uploadConcurrency by viewModel.uploadConcurrency.collectAsStateWithLifecycle(initialValue = 3)

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // 把已保存设置灌入表单（仅当字段仍处于默认值时，避免覆盖用户正在编辑的内容）
    LaunchedEffect(settings) {
        viewModel.loadFrom(settings)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("自动备份") },
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            SwitchRow(
                title = "开启自动备份",
                subtitle = "使用系统 WorkManager 调度，App 关闭后仍可执行",
                checked = enabled,
                onCheckedChange = viewModel::setEnabled
            )

            Spacer(Modifier.height(16.dp))
            SectionTitle("备份间隔")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BackupInterval.entries.forEach { opt ->
                    FilterChip(
                        selected = interval == opt,
                        onClick = { viewModel.setInterval(opt) },
                        label = { Text(opt.label) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            SwitchRow(
                title = "仅 Wi-Fi 环境",
                subtitle = "避免消耗移动流量",
                checked = wifiOnly,
                enabled = true,
                onCheckedChange = viewModel::setWifiOnly
            )
            SwitchRow(
                title = "仅充电时",
                subtitle = "避免耗尽电池",
                checked = chargingOnly,
                onCheckedChange = viewModel::setChargingOnly
            )

            Spacer(Modifier.height(16.dp))
            SectionTitle("上传性能")
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("同时上传文件数", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.weight(1f))
                Text(
                    "$uploadConcurrency",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Slider(
                value = uploadConcurrency.toFloat(),
                onValueChange = { viewModel.setUploadConcurrency(it.toInt()) },
                valueRange = 1f..8f,
                steps = 7,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "并发越高整体速度越快，但会占用更多连接与内存；网络较差时建议调低。修改后下次备份生效。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    viewModel.save(context)
                    scope.launch { snackbarHostState.showSnackbar("设置已保存") }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.Bolt, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("保存设置")
            }

            Spacer(Modifier.height(12.dp))
            Text(
                "提示：每个文件夹也可在「主界面」单独开关是否参与自动备份。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
