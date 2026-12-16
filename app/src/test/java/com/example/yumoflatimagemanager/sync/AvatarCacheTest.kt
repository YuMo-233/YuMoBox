package com.example.yumoflatimagemanager.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 头像缓存上限的纯逻辑（ADR 0028）。编解码本身走 android.util.Base64，
 * 不在 JVM 单测范围；这里只锁"多大的头像值得进 SharedPreferences"。
 */
class AvatarCacheTest {

    @Test
    fun `普通头像大小允许缓存`() {
        assertTrue(AvatarCache.shouldCache(1))
        assertTrue(AvatarCache.shouldCache(50 * 1024))
        assertTrue(AvatarCache.shouldCache(AvatarCache.MAX_BYTES))
    }

    @Test
    fun `超过上限不缓存`() {
        assertFalse(AvatarCache.shouldCache(AvatarCache.MAX_BYTES + 1))
    }

    @Test
    fun `空数据不缓存`() {
        assertFalse(AvatarCache.shouldCache(0))
    }
}
