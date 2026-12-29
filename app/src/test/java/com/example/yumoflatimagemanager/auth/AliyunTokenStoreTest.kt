package com.example.yumoflatimagemanager.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 令牌安全落盘契约 + 滚动刷新覆盖写回（阿里云盘 refresh_token 滚动签发，旧值刷新即失效）。 */
class AliyunTokenStoreTest {

    /** 模拟"加密存储"：落盘值与明文不同，读回等于明文。 */
    private class EncryptingFake : SecureTokenStore {
        val raw = linkedMapOf<String, String>()
        override fun read(key: String): String? {
            val v = raw[key] ?: return null
            return String(java.util.Base64.getDecoder().decode(v))
        }

        override fun write(key: String, value: String) {
            raw[key] = java.util.Base64.getEncoder().encodeToString(value.toByteArray())
        }

        override fun delete(key: String) {
            raw.remove(key)
        }
    }

    @Test
    fun saveAndLoadRoundTrips() {
        val secure = EncryptingFake()
        val store = AliyunTokenStore(secure)
        store.saveRefreshToken("aliyun-1", "refresh-token-1")
        assertEquals("refresh-token-1", store.loadRefreshToken("aliyun-1"))
        assertTrue(store.hasRefreshToken("aliyun-1"))
        // 落盘是密文，不是明文
        assertFalse(secure.raw.entries.any { it.value == "refresh-token-1" })
    }

    @Test
    fun rollingRefreshOverwritesLatestToken() {
        val secure = EncryptingFake()
        val store = AliyunTokenStore(secure)
        store.saveRefreshToken("aliyun-1", "refresh-token-1")
        store.saveRefreshToken("aliyun-1", "refresh-token-2")
        // 旧值刷新即失效，必须只有最新值
        assertEquals("refresh-token-2", store.loadRefreshToken("aliyun-1"))
        val key = store.key("aliyun-1")
        assertEquals(1, secure.raw.entries.count { it.key == key })
    }

    @Test
    fun accountsAreIsolated() {
        val secure = EncryptingFake()
        val store = AliyunTokenStore(secure)
        store.saveRefreshToken("aliyun-1", "rt-1")
        store.saveRefreshToken("aliyun-2", "rt-2")
        assertEquals("rt-1", store.loadRefreshToken("aliyun-1"))
        assertEquals("rt-2", store.loadRefreshToken("aliyun-2"))
    }

    @Test
    fun deleteClearsToken() {
        val secure = EncryptingFake()
        val store = AliyunTokenStore(secure)
        store.saveRefreshToken("aliyun-1", "rt-1")
        store.deleteRefreshToken("aliyun-1")
        assertNull(store.loadRefreshToken("aliyun-1"))
        assertFalse(store.hasRefreshToken("aliyun-1"))
    }

    @Test
    fun authRefIsAPointerNotTheToken() {
        assertEquals("aliyun_secure_store", ALIYUN_AUTH_REF)
        assertEquals("aliyun_secure_store", aliyunAuthRefPointer())
    }
}
