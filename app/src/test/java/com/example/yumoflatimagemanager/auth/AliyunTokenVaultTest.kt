package com.example.yumoflatimagemanager.auth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import javax.crypto.spec.SecretKeySpec

/**
 * 加密令牌库测试：硬编码固定 key + 字面量，断言明文不落盘、解密回读正确、损坏数据返回 null。
 */
@RunWith(RobolectricTestRunner::class)
class AliyunTokenVaultTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun newVault(prefsName: String): EncryptedAliyunTokenVault {
        val key = SecretKeySpec(ByteArray(32) { index -> (index + 1).toByte() }, "AES")
        val cipher = AesGcmTokenCipher { key }
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        return EncryptedAliyunTokenVault(context, cipher, prefsName)
    }

    @Test
    fun saveThenLoad_roundTrip_andNoPlaintextOnDisk() {
        val vault = newVault("aliyun_token_vault_test_roundtrip")
        val saved = vault.save(
            AliyunStoredCredentials(
                refreshToken = "rt_plain_should_not_persist",
                accessToken = "at_plain_should_not_persist",
                accessExpiresAtMillis = 1_700_000_000_000L
            )
        )
        assertThat(saved).isTrue()

        val raw = context.getSharedPreferences("aliyun_token_vault_test_roundtrip", Context.MODE_PRIVATE)
            .getString("credentials_v1", null)
        assertThat(raw).isNotNull()
        assertThat(raw).doesNotContain("rt_plain_should_not_persist")
        assertThat(raw).doesNotContain("at_plain_should_not_persist")
        assertThat(raw).doesNotContain("refresh_token")
        assertThat(raw).doesNotContain("access_token")

        val loaded = vault.load()
        assertThat(loaded).isNotNull()
        assertThat(loaded?.refreshToken).isEqualTo("rt_plain_should_not_persist")
        assertThat(loaded?.accessToken).isEqualTo("at_plain_should_not_persist")
        assertThat(loaded?.accessExpiresAtMillis).isEqualTo(1_700_000_000_000L)
    }

    @Test
    fun load_returnsNull_whenCiphertextTampered() {
        val prefsName = "aliyun_token_vault_test_tamper"
        val vault = newVault(prefsName)
        vault.save(AliyunStoredCredentials(refreshToken = "rt_ok", accessToken = "at_ok", accessExpiresAtMillis = 1L))
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val raw = prefs.getString("credentials_v1", null)
        assertThat(raw).isNotNull()
        // 篡改密文：保持 base64 可解码但内容错误，解密必须失败并返回 null（不抛异常）。
        prefs.edit().putString("credentials_v1", "A" + raw!!.substring(1)).commit()

        val loaded = vault.load()
        assertThat(loaded).isNull()
    }

    @Test
    fun clear_removesStoredCredentials() {
        val vault = newVault("aliyun_token_vault_test_clear")
        vault.save(AliyunStoredCredentials(refreshToken = "rt_clear", accessToken = "at_clear", accessExpiresAtMillis = 2L))
        assertThat(vault.load()).isNotNull()

        val cleared = vault.clear()

        assertThat(cleared).isTrue()
        assertThat(vault.load()).isNull()
    }
}
