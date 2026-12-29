package com.example.yumoflatimagemanager.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 多站点自动轮换：坏一个换下一个、恢复回高优先源、全冷却显式引导。 */
class AuthSourceRotationTest {

    private fun candidate(sourceId: String, endpoint: String, priority: Int, enabled: Boolean = true) =
        AuthSourceCandidate(sourceId, endpoint, priority, enabled)

    @Test
    fun exponentialBackoffIsBaseTimesTwoNMinusOne() {
        // 写死字面量，不拿生产常量自证。
        assertEquals(1_000L, AuthSourceRotation.exponentialBackoff(1))
        assertEquals(2_000L, AuthSourceRotation.exponentialBackoff(2))
        assertEquals(4_000L, AuthSourceRotation.exponentialBackoff(3))
        assertEquals(60_000L, AuthSourceRotation.exponentialBackoff(7))
        assertEquals(0L, AuthSourceRotation.exponentialBackoff(0))
    }

    @Test
    fun nextAvailablePicksHighestPriorityEnabledSource() {
        var now = 10_000L
        val rotation = AuthSourceRotation(
            listOf(
                candidate("s-low", "https://s-low", 50),
                candidate("s-high", "https://s-high", 10),
            ),
            clock = { now },
        )
        assertEquals("s-high", rotation.nextAvailable()?.sourceId)
    }

    @Test
    fun failureCoolsDownAndNextAvailableSwitchesToNextSource() {
        var now = 1_000L
        val rotation = AuthSourceRotation(
            listOf(
                candidate("s-a", "https://a", 10),
                candidate("s-b", "https://b", 20),
            ),
            clock = { now },
            backoffMs = { 5_000L },
        )

        assertEquals("s-a", rotation.nextAvailable()?.sourceId)
        rotation.onFailure("s-a", "401")

        // 坏一个 → 换下一个
        assertEquals("s-b", rotation.nextAvailable()?.sourceId)
        assertTrue(rotation.isCoolingDown("s-a", now))
        assertFalse(rotation.allCoolingDown(now))
    }

    @Test
    fun recoveryReturnsToHighestPrioritySourceAfterCooldown() {
        var now = 1_000L
        val rotation = AuthSourceRotation(
            listOf(
                candidate("s-a", "https://a", 10),
                candidate("s-b", "https://b", 20),
            ),
            clock = { now },
            backoffMs = { 5_000L },
        )
        rotation.onFailure("s-a", "boom")
        assertEquals("s-b", rotation.nextAvailable()?.sourceId)

        // 冷却到期后恢复回高优先源
        now = 7_000L
        rotation.onSuccess("s-a")
        assertEquals("s-a", rotation.nextAvailable()?.sourceId)
    }

    @Test
    fun allCoolingDownIsTrueOnlyWhenEveryEnabledSourceIsCooling() {
        var now = 1_000L
        val rotation = AuthSourceRotation(
            listOf(
                candidate("s-a", "https://a", 10),
                candidate("s-b", "https://b", 20),
            ),
            clock = { now },
            backoffMs = { 5_000L },
        )
        rotation.onFailure("s-a", "x")
        assertFalse(rotation.allCoolingDown(now))

        rotation.onFailure("s-b", "y")
        assertTrue(rotation.allCoolingDown(now))
        assertNull(rotation.nextAvailable())
    }

    @Test
    fun replaceCandidatesUpdatesEndpointAndDropsUnknownRuntimeState() {
        var now = 1_000L
        val rotation = AuthSourceRotation(
            listOf(
                candidate("s-a", "https://a-old", 10),
                candidate("s-b", "https://b", 20),
            ),
            clock = { now },
            backoffMs = { 5_000L },
        )
        rotation.onFailure("s-a", "x")
        assertTrue(rotation.isCoolingDown("s-a", now))

        // 运行时更新：替换 s-a 端点，去掉 s-b，追加 s-c。
        rotation.replaceCandidates(
            listOf(
                candidate("s-a", "https://a-new", 10),
                candidate("s-c", "https://c", 30),
            )
        )
        assertEquals("https://a-new", rotation.candidate("s-a")?.endpoint)
        assertNull(rotation.candidate("s-b"))
        assertTrue(rotation.candidate("s-c") != null)
        // s-b 已被移除，其运行时状态被清理
        assertFalse(rotation.isCoolingDown("s-b", now))
    }

    @Test
    fun disabledSourcesAreNeverSelected() {
        var now = 1_000L
        val rotation = AuthSourceRotation(
            listOf(
                candidate("s-a", "https://a", 10, enabled = false),
                candidate("s-b", "https://b", 20),
            ),
            clock = { now },
        )
        assertEquals("s-b", rotation.nextAvailable()?.sourceId)
        assertEquals(1, rotation.enabledCount())
    }
}
