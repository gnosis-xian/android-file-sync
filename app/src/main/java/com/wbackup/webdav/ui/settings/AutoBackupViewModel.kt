package com.wbackup.webdav.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wbackup.webdav.AppContainer
import com.wbackup.webdav.data.prefs.AutoBackupSettings
import com.wbackup.webdav.domain.model.BackupInterval
import com.wbackup.webdav.work.BackupScheduler
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 自动备份设置 ViewModel：维护开关 / 间隔 / Wi-Fi 限制 / 充电限制，并落库 + 重排 WorkManager。
 */
class AutoBackupViewModel(container: AppContainer) : ViewModel() {

    private val repo = container.settingsRepository

    val settings: Flow<AutoBackupSettings> = repo.autoBackupSettings

    private val _enabled = MutableStateFlow(false)
    private val _interval = MutableStateFlow(BackupInterval.DEFAULT)
    private val _wifiOnly = MutableStateFlow(true)
    private val _chargingOnly = MutableStateFlow(false)
    private val _uploadConcurrency = MutableStateFlow(DEFAULT_UPLOAD_CONCURRENCY)

    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val interval: StateFlow<BackupInterval> = _interval.asStateFlow()
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()
    val chargingOnly: StateFlow<Boolean> = _chargingOnly.asStateFlow()
    val uploadConcurrency: StateFlow<Int> = _uploadConcurrency.asStateFlow()

    init {
        viewModelScope.launch {
            // 只在创建时灌入一次已保存设置；不能跟着 settings Flow 反复 loadFrom，
            // 否则后台备份完成调用 markAutoRun 等任意 DataStore 写入都会重置用户未保存的编辑。
            loadFrom(repo.currentAutoBackupSettings())
            _uploadConcurrency.value = repo.currentUploadConcurrency()
        }
    }

    fun loadFrom(s: AutoBackupSettings) {
        _enabled.value = s.enabled
        _interval.value = s.interval
        _wifiOnly.value = s.wifiOnly
        _chargingOnly.value = s.chargingOnly
    }

    fun setEnabled(v: Boolean) { _enabled.value = v }
    fun setInterval(v: BackupInterval) { _interval.value = v }
    fun setWifiOnly(v: Boolean) { _wifiOnly.value = v }
    fun setChargingOnly(v: Boolean) { _chargingOnly.value = v }
    fun setUploadConcurrency(v: Int) { _uploadConcurrency.value = v.coerceIn(1, 8) }

    fun save(context: Context) = viewModelScope.launch {
        repo.updateAutoBackup(
            enabled = _enabled.value,
            interval = _interval.value,
            wifiOnly = _wifiOnly.value,
            chargingOnly = _chargingOnly.value
        )
        repo.setUploadConcurrency(_uploadConcurrency.value)
        BackupScheduler.apply(
            context.applicationContext,
            AutoBackupSettings(
                enabled = _enabled.value,
                interval = _interval.value,
                wifiOnly = _wifiOnly.value,
                chargingOnly = _chargingOnly.value
            )
        )
    }

    private companion object {
        const val DEFAULT_UPLOAD_CONCURRENCY = 3
    }
}
