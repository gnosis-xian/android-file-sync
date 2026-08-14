package com.wbackup.webdav.data.prefs

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 基于 Android Keystore 的轻量加密存储，用于保存 WebDAV 密码。
 *
 * 设计说明：
 * - 密钥由系统 Keystore 托管（[KEY_ALIAS]），应用无法导出，卸载即销毁。
 * - 采用 AES/GCM/NoPadding，每次加密生成随机 IV，IV 与密文一起以
 *   `Base64(iv):Base64(cipherText)` 的形式落到 SharedPreferences。
 * - 不引入 androidx.security 的 alpha 依赖，避免版本不稳定带来的构建风险。
 *
 * 安全边界：这解决的是「密码不以明文躺在磁盘上」的问题；设备被 root 后
 * 仍可能被攻击，符合需求「不做文件加密，依赖服务端自身安全」的定位。
 */
class SecureStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 写入明文，内部自动加密；传入 null 表示清除。 */
    fun putString(key: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(key).apply()
            return
        }
        val encrypted = runCatching { encrypt(value) }.getOrElse {
            Log.e(TAG, "加密失败，放弃写入 key=$key", it)
            return
        }
        prefs.edit().putString(key, encrypted).apply()
    }

    /** 读取并解密；解密失败（例如密钥失效）时返回 null 而不是抛异常。 */
    fun getString(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        return runCatching { decrypt(stored) }.getOrElse {
            Log.w(TAG, "解密失败，可能是密钥已失效，清除该项 key=$key", it)
            prefs.edit().remove(key).apply()
            null
        }
    }

    fun clear() = prefs.edit().clear().apply()

    // ---------------------------------------------------------------------

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherText = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + SEPARATOR +
            Base64.encodeToString(cipherText, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val parts = stored.split(SEPARATOR)
        require(parts.size == 2) { "密文格式不合法" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val cipherText = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // 不要求用户认证，否则后台定时备份取不到密码
            .setUserAuthenticationRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val TAG = "SecureStore"
        private const val PREFS_NAME = "webdav_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "webdav_backup_credential_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val SEPARATOR = ":"

        const val KEY_PASSWORD = "webdav_password"
    }
}
