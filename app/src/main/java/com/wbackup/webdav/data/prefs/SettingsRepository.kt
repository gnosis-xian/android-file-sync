package com.wbackup.webdav.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.wbackup.webdav.domain.model.BackupInterval
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "backup_settings")

/**
 * WebDAV 服务器连接配置（密码不在此结构中持久化，单独走 [SecureStore]）。
 *
 * 支持「内网 + 外网」双地址：备份时优先走内网（局域网），内网不可达再回退外网。
 */
data class ServerConfig(
    /** 内网（局域网）地址，备份时优先选用 */
    val internalUrl: String = "",
    /** 外网地址，作为内网不可达时的兜底通道 */
    val externalUrl: String = "",
    val username: String = "",
    val password: String = "",
    /** 是否信任自签名证书，对应需求「八、3 支持自签名证书（可选信任）」 */
    val allowSelfSignedCert: Boolean = false
) {
    /** 至少配置了一个地址才算可用 */
    val isConfigured: Boolean get() = internalUrl.isNotBlank() || externalUrl.isNotBlank()

    /** 兼容历史用法：返回当前生效的单一地址（优先内网） */
    val baseUrl: String get() = internalUrl.ifBlank { externalUrl }
}

/**
 * 自动备份的全局设置，对应需求「六、自动定时备份」。
 */
data class AutoBackupSettings(
    val enabled: Boolean = false,
    val interval: BackupInterval = BackupInterval.DEFAULT,
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val lastAutoRunTime: Long = 0L
)

/**
 * 基于 DataStore(Preferences) 的设置仓库。
 * 所有读取都以 Flow 暴露，UI 层直接 collect，改动即时生效。
 */
class SettingsRepository(
    private val context: Context,
    private val secureStore: SecureStore
) {

    val serverConfig: Flow<ServerConfig> = context.dataStore.data.map { prefs ->
        ServerConfig(
            internalUrl = prefs[KEY_INTERNAL_URL].orEmpty(),
            externalUrl = prefs[KEY_EXTERNAL_URL].orEmpty(),
            username = prefs[KEY_USERNAME].orEmpty(),
            password = secureStore.getString(SecureStore.KEY_PASSWORD).orEmpty(),
            allowSelfSignedCert = prefs[KEY_ALLOW_SELF_SIGNED] ?: false
        )
    }

    val autoBackupSettings: Flow<AutoBackupSettings> = context.dataStore.data.map { prefs ->
        AutoBackupSettings(
            enabled = prefs[KEY_AUTO_ENABLED] ?: false,
            interval = BackupInterval.fromHours(prefs[KEY_AUTO_INTERVAL_HOURS]),
            wifiOnly = prefs[KEY_AUTO_WIFI_ONLY] ?: true,
            chargingOnly = prefs[KEY_AUTO_CHARGING_ONLY] ?: false,
            lastAutoRunTime = prefs[KEY_LAST_AUTO_RUN] ?: 0L
        )
    }

    /** 同时上传的文件数（并发度），默认 3，范围 1..8 */
    val uploadConcurrency: Flow<Int> = context.dataStore.data.map { prefs ->
        (prefs[KEY_UPLOAD_CONCURRENCY]?.toInt() ?: DEFAULT_UPLOAD_CONCURRENCY).coerceIn(1, 8)
    }

    /** 供后台任务同步读取当前配置 */
    suspend fun currentServerConfig(): ServerConfig = serverConfig.first()

    suspend fun currentAutoBackupSettings(): AutoBackupSettings = autoBackupSettings.first()

    suspend fun currentUploadConcurrency(): Int = uploadConcurrency.first()

    suspend fun setUploadConcurrency(value: Int) {
        context.dataStore.edit { it[KEY_UPLOAD_CONCURRENCY] = value.coerceIn(1, 8).toLong() }
    }

    suspend fun saveServerConfig(config: ServerConfig) {
        // 密码走 Keystore 加密通道，不落在 DataStore 里
        secureStore.putString(SecureStore.KEY_PASSWORD, config.password)
        context.dataStore.edit { prefs ->
            prefs[KEY_INTERNAL_URL] = config.internalUrl.trim()
            prefs[KEY_EXTERNAL_URL] = config.externalUrl.trim()
            prefs[KEY_USERNAME] = config.username.trim()
            prefs[KEY_ALLOW_SELF_SIGNED] = config.allowSelfSignedCert
        }
    }

    suspend fun updateAutoBackup(
        enabled: Boolean? = null,
        interval: BackupInterval? = null,
        wifiOnly: Boolean? = null,
        chargingOnly: Boolean? = null
    ) {
        context.dataStore.edit { prefs ->
            enabled?.let { prefs[KEY_AUTO_ENABLED] = it }
            interval?.let { prefs[KEY_AUTO_INTERVAL_HOURS] = it.hours }
            wifiOnly?.let { prefs[KEY_AUTO_WIFI_ONLY] = it }
            chargingOnly?.let { prefs[KEY_AUTO_CHARGING_ONLY] = it }
        }
    }

    suspend fun markAutoRun(time: Long = System.currentTimeMillis()) {
        context.dataStore.edit { it[KEY_LAST_AUTO_RUN] = time }
    }

    private companion object {
        const val DEFAULT_UPLOAD_CONCURRENCY = 3

        val KEY_INTERNAL_URL = stringPreferencesKey("server_internal_url")
        val KEY_EXTERNAL_URL = stringPreferencesKey("server_external_url")
        val KEY_USERNAME = stringPreferencesKey("server_username")
        val KEY_ALLOW_SELF_SIGNED = booleanPreferencesKey("server_allow_self_signed")

        val KEY_AUTO_ENABLED = booleanPreferencesKey("auto_backup_enabled")
        val KEY_AUTO_INTERVAL_HOURS = longPreferencesKey("auto_backup_interval_hours")
        val KEY_AUTO_WIFI_ONLY = booleanPreferencesKey("auto_backup_wifi_only")
        val KEY_AUTO_CHARGING_ONLY = booleanPreferencesKey("auto_backup_charging_only")
        val KEY_LAST_AUTO_RUN = longPreferencesKey("auto_backup_last_run")

        val KEY_UPLOAD_CONCURRENCY = longPreferencesKey("upload_concurrency")
    }
}
