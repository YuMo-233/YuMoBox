package com.example.yumoflatimagemanager.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 阿里云盘凭据的加密存储（Item 388 第 2 步）。
 *
 * 明文只存在于内存；落盘形态是 Keystore AES-GCM 密文（Base64），不写明文、不进仓库/BuildConfig/raw。
 * refresh_token 约 90 天且刷新即轮换，access_token 约 2h；两者都存，续期后覆盖为新值。
 */
data class AliyunStoredCredentials(
    val refreshToken: String,
    val accessToken: String = "",
    val accessExpiresAtMillis: Long = 0L
)

interface AliyunTokenStore {
    fun load(): AliyunStoredCredentials?
    fun save(credentials: AliyunStoredCredentials): Boolean
    fun clear(): Boolean
}

/**
 * AES-GCM 加解密器：密钥由 [keyProvider] 提供（生产为 Android Keystore，单测为固定测试密钥）。
 * 输出格式：Base64(12 字节 IV || 密文 || 16 字节 GCM Tag)。
 */
class AesGcmTokenCipher(private val keyProvider: () -> SecretKey) {

    fun encryptToBase64(plainText: String): String {
        val iv = ByteArray(IV_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + cipherText, Base64.NO_WRAP)
    }

    /** 解密失败（密钥不匹配 / 密文被改 / 格式损坏）返回 null，由调用方按未授权处理，不抛异常。 */
    fun decryptFromBase64(encoded: String): String? = runCatching {
        val raw = Base64.decode(encoded, Base64.NO_WRAP)
        if (raw.size <= IV_LENGTH_BYTES) return@runCatching null
        val iv = raw.copyOfRange(0, IV_LENGTH_BYTES)
        val cipherText = raw.copyOfRange(IV_LENGTH_BYTES, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }.getOrNull()

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH_BYTES = 12
        private const val TAG_LENGTH_BITS = 128
    }
}

/** Android Keystore 里的不可导出 AES-256-GCM 密钥（别名固定，首次使用生成）。 */
object AndroidKeystoreAesKeyProvider {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "yumobox_aliyun_token_aes_gcm_v1"

    fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

/**
 * 基于私有 SharedPreferences + [AesGcmTokenCipher] 的令牌库。
 * prefs 里只有一个 base64 密文键，任何明文 token 都不会落盘。
 */
class EncryptedAliyunTokenVault(
    context: Context,
    private val cipher: AesGcmTokenCipher,
    prefsName: String = PREFS_NAME
) : AliyunTokenStore {

    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun load(): AliyunStoredCredentials? {
        val blob = prefs.getString(KEY_CREDENTIALS, null) ?: return null
        val json = cipher.decryptFromBase64(blob) ?: return null
        return runCatching {
            val obj = JSONObject(json)
            val refresh = obj.optString("refresh_token", "")
            if (refresh.isBlank()) {
                null
            } else {
                AliyunStoredCredentials(
                    refreshToken = refresh,
                    accessToken = obj.optString("access_token", ""),
                    accessExpiresAtMillis = obj.optLong("expires_at", 0L)
                )
            }
        }.getOrNull()
    }

    override fun save(credentials: AliyunStoredCredentials): Boolean = runCatching {
        val json = JSONObject()
            .put("refresh_token", credentials.refreshToken)
            .put("access_token", credentials.accessToken)
            .put("expires_at", credentials.accessExpiresAtMillis)
            .toString()
        val blob = cipher.encryptToBase64(json)
        prefs.edit().putString(KEY_CREDENTIALS, blob).commit()
    }.getOrDefault(false)

    override fun clear(): Boolean = runCatching {
        prefs.edit().remove(KEY_CREDENTIALS).commit()
    }.getOrDefault(false)

    companion object {
        const val PREFS_NAME = "aliyun_token_vault"
        private const val KEY_CREDENTIALS = "credentials_v1"
    }
}
