package com.example.yumoflatimagemanager.auth

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 令牌缓存复用判定：必须留 5 分钟提前量，否则临界瞬间会拿到"马上过期"的令牌。
 */
class TokenCacheTest {

    @Test
    fun `离过期超过 5 分钟可复用`() {
        val now = 1_000_000L
        // 过期还有 10 分钟
        assertThat(MsalAuthManager.shouldReuse(now + 10 * 60_000L, now)).isTrue()
    }

    @Test
    fun `恰好 5 分钟不可复用`() {
        val now = 1_000_000L
        // 边界：expiresAt - now == 5min，不满足 ">"，判不可复用
        assertThat(MsalAuthManager.shouldReuse(now + 5 * 60_000L, now)).isFalse()
    }

    @Test
    fun `不足 5 分钟不可复用`() {
        val now = 1_000_000L
        assertThat(MsalAuthManager.shouldReuse(now + 4 * 60_000L, now)).isFalse()
    }

    @Test
    fun `已过期不可复用`() {
        val now = 1_000_000L
        assertThat(MsalAuthManager.shouldReuse(now - 1_000L, now)).isFalse()
    }

    @Test
    fun `过期时间未知 0 不可复用`() {
        assertThat(MsalAuthManager.shouldReuse(0L, 1_000_000L)).isFalse()
    }
}