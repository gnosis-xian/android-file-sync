package com.wbackup.webdav.ui.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.data.prefs.ServerConfig
import com.wbackup.webdav.webdav.ConnectionTestResult
import com.wbackup.webdav.webdav.WebDavClient
import com.wbackup.webdav.webdav.TransferChannelSelector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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

    init {
        // 只在 ViewModel 创建时读取一次已保存配置灌入表单：
        // 不能跟着 config Flow 反复 loadFrom——DataStore 异步发射若晚于用户输入，
        // 「表单全空才加载」的判断会失效并覆盖用户刚输入的内容；
        // 反过来，把保存后的配置重新灌回表单也会冲掉用户正在编辑的字段。
        viewModelScope.launch { loadFrom(repo.currentServerConfig()) }
    }

    /** 把已保存配置灌入表单字段（仅初始化时调用一次） */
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
        try {
            val choice = TransferChannelSelector.select(currentConfig())
            _testResult.value = if (choice != null) {
                ConnectionTestResult(true, "「${choice.channel.label}」通道连接成功（${choice.url}）")
            } else {
                ConnectionTestResult(false, "内网与外网地址均无法连接，请检查地址、账号或网络")
            }
        } catch (e: CancellationException) {
            throw e // 页面退出导致协程取消时不应把它伪装成连接失败
        } catch (t: Throwable) {
            _testResult.value = ConnectionTestResult(false, "连接测试异常：${t.message ?: t.javaClass.simpleName}")
        } finally {
            _testing.value = false
        }
    }

    /**
     * 保存配置，落库完成后再回调 [onSaved]。
     * 不能「调用 save 后立即在屏幕侧 onBack」：屏幕出栈会回收 ViewModel、
     * 取消 viewModelScope 中尚未完成的 DataStore/Keystore 写入，造成保存静默丢失。
     */
    fun save(onSaved: () -> Unit = {}) = viewModelScope.launch {
        repo.saveServerConfig(currentConfig())
        onSaved()
    }
}
