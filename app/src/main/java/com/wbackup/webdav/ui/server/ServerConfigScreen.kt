package com.wbackup.webdav.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wbackup.webdav.ui.LocalViewModelFactory
import com.wbackup.webdav.ui.components.SectionTitle
import com.wbackup.webdav.ui.components.SwitchRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerConfigScreen(
    onBack: () -> Unit,
    onNavigate: (String) -> Unit = {},
    viewModel: ServerConfigViewModel = viewModel(factory = LocalViewModelFactory.current)
) {
    val config by viewModel.config.collectAsStateWithLifecycle(initialValue = com.wbackup.webdav.data.prefs.ServerConfig())
    val internalUrl by viewModel.internalUrl.collectAsStateWithLifecycle()
    val externalUrl by viewModel.externalUrl.collectAsStateWithLifecycle()
    val username by viewModel.username.collectAsStateWithLifecycle()
    val password by viewModel.password.collectAsStateWithLifecycle()
    val allowSelfSigned by viewModel.allowSelfSigned.collectAsStateWithLifecycle()
    val testing by viewModel.testing.collectAsStateWithLifecycle()
    val testResult by viewModel.testResult.collectAsStateWithLifecycle()

    // 把已保存配置灌入表单（仅在配置变化且表单仍为空时）
    LaunchedEffect(config) {
        if (internalUrl.isEmpty() && externalUrl.isEmpty() && username.isEmpty() && password.isEmpty() && !allowSelfSigned) {
            viewModel.loadFrom(config)
        }
    }

    var showPwd by remember { mutableStateOf(false) }

    val scrollState = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("服务器配置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors()
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(16.dp)
        ) {
            SectionTitle("连接信息（内网优先，外网兜底）")
            OutlinedTextField(
                value = internalUrl,
                onValueChange = viewModel::onInternalUrlChange,
                label = { Text("内网地址（局域网，可选）") },
                placeholder = { Text("例如 http://192.168.1.10:5244/dav") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().testTag("et_internal_url")
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = externalUrl,
                onValueChange = viewModel::onExternalUrlChange,
                label = { Text("外网地址（可选）") },
                placeholder = { Text("例如 https://cloud.example.com/dav") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().testTag("et_external_url")
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = username,
                onValueChange = viewModel::onUsernameChange,
                label = { Text("用户名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("et_username")
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = password,
                onValueChange = viewModel::onPasswordChange,
                label = { Text("密码") },
                singleLine = true,
                visualTransformation = if (showPwd) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPwd = !showPwd }) {
                        Icon(
                            if (showPwd) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showPwd) "隐藏密码" else "显示密码"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("et_password")
            )

            Spacer(Modifier.height(8.dp))
            SwitchRow(
                title = "信任自签名证书",
                subtitle = "仅在局域网自建服务、明确知晓风险时开启",
                checked = allowSelfSigned,
                onCheckedChange = viewModel::onAllowSelfSignedChange
            )

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { viewModel.testConnection() },
                enabled = !testing && (internalUrl.isNotBlank() || externalUrl.isNotBlank()),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (testing) {
                    Text("连接测试中…")
                } else {
                    Icon(Icons.Outlined.Wifi, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("测试连接")
                }
            }

            testResult?.let { result ->
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                ) {
                    Icon(
                        imageVector = if (result.success) Icons.Outlined.CloudDone else Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = if (result.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        result.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (result.success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Button(onClick = onBack) { Text("取消") }
                Spacer(Modifier.width(12.dp))
                Button(onClick = {
                    viewModel.save()
                    onBack()
                }) { Text("保存") }
            }
        }
    }
}
