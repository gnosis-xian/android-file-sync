package com.wbackup.webdav.ui.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.data.prefs.ServerConfig
import com.wbackup.webdav.webdav.ConnectionTestResult
import com.wbackup.webdav.webdav.WebDavClient
import com.wbackup.webdav.webdav.TransferChannelSelector
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.io.use

/**
 * 服务器配置 ViewModel：维护表单字段、测试连接、保存到 DataStore。
 */
class ServerConfigViewModel(container: AppContainer) : ViewModel() {

    private val repo = container.settingsRepository

    val config: Flow<ServerConfig> = repo.serverConfig

    private val _internalUrl = MutableStateFlow("")
    private val _externalUrl = MutableStateFlow("")
    private val _username = MutableStateFlow("")
    private val _password = MutableStateFlow("")
    private val _allowSelfSigned = MutableStateFlow(false)

    val internalUrl: StateFlow<String> = _internalUrl.asStateFlow()
    val externalUrl: StateFlow<String> = _externalUrl.asStateFlow()
    val username: StateFlow<String> = _username.asStateFlow()
    val password: StateFlow<String> = _password.asStateFlow()
    val allowSelfSigned: StateFlow<Boolean> = _allowSelfSigned.asStateFlow()

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing.asStateFlow()

    private val _testResult = MutableStateFlow<ConnectionTestResult?>(null)
    val testResult: StateFlow<ConnectionTestResult?> = _testResult.asStateFlow()

    /** 把已保存配置灌入表单字段（屏幕首次组合时调用） */
    fun loadFrom(cfg: ServerConfig) {
        _internalUrl.value = cfg.internalUrl
        _externalUrl.value = cfg.externalUrl
        _username.value = cfg.username
        _password.value = cfg.password
        _allowSelfSigned.value = cfg.allowSelfSignedCert
    }

    fun onInternalUrlChange(v: String) { _internalUrl.value = v }
    fun onExternalUrlChange(v: String) { _externalUrl.value = v }
    fun onUsernameChange(v: String) { _username.value = v }
    fun onPasswordChange(v: String) { _password.value = v }
    fun onAllowSelfSignedChange(v: Boolean) { _allowSelfSigned.value = v }

    private fun currentConfig(): ServerConfig = ServerConfig(
        internalUrl = _internalUrl.value.trim(),
        externalUrl = _externalUrl.value.trim(),
        username = _username.value.trim(),
        password = _password.value,
        allowSelfSignedCert = _allowSelfSigned.value
    )

    fun testConnection() = viewModelScope.launch {
        _testing.value = true
        _testResult.value = null
        val result = try {
            val choice = TransferChannelSelector.select(currentConfig())
            if (choice != null) {
                ConnectionTestResult(true, "「${choice.channel.label}」通道连接成功（${choice.url}）")
            } else {
                ConnectionTestResult(false, "内网与外网地址均无法连接，请检查地址、账号或网络")
            }
        } catch (t: Throwable) {
            ConnectionTestResult(false, "连接测试异常：${t.message ?: t.javaClass.simpleName}")
        }
        _testResult.value = result
        _testing.value = false
    }

    fun save() = viewModelScope.launch {
        repo.saveServerConfig(currentConfig())
    }
}
