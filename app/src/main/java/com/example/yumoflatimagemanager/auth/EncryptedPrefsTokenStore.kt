package com.example.yumoflatimagemanager.auth

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.File

/**
 * 生产用安全落盘实现（Item 388）。
 * refresh_token 走 EncryptedSharedPreferences（Android Keystore AES-GCM 包裹），
 * 值落盘即为密文，绝不进 SQLite / 状态文件 / 同步白名单。
 */
class EncryptedPrefsTokenStore(context: Context) : SecureTokenStore {

    private val masterKey: MasterKey =
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

    private val prefs = EncryptedSharedPreferences.create(
        context,
        FILE_NAME,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    override fun read(key: String): String? = prefs.getString(key, null)

    override fun write(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun delete(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        private const val FILE_NAME = "aliyun_token_secure"
        fun backingFile(context: Context): File =
            File(context.applicationContext.filesDir, "shared_prefs/$FILE_NAME.xml")
    }
}
