package com.example.yumoflatimagemanager.feature.filter.manager

import com.example.yumoflatimagemanager.data.model.TagData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三段式筛选的纯计算部分（ADR 0022 Q3：筛选属于"算错一行就静默错图"的高危纯逻辑）。
 * 覆盖 ADR 0010（残缺身份不参与候选）与 ADR 0006（视频大小护栏）。
 */
class FilterEngineTest {

    private fun tagData(
        id: Long,
        hashes: List<String> = emptyList(),
        sizes: Map<String, Long> = emptyMap()
    ) = TagData(id = id, name = "t$id").apply {
        images = hashes.associateWith { TagData.ImageIdentity(size = sizes[it]) }.toMutableMap()
    }

    private val imageHash = "a".repeat(64)     // 图片：64 位 SHA-256
    private val videoHash = "b".repeat(16)     // 视频：16 位 dHash

    // ==================== collectCandidateSizes（大小预筛的候选集） ====================

    @Test
    fun `标签集合为空时候选集为空`() {
        val (sizes, incomplete) = FilterEngine.collectCandidateSizes(emptySet(), listOf(tagData(1)))
        assertTrue(sizes.isEmpty())
        assertEquals(0, incomplete)
    }

    @Test
    fun `只收完整身份的尺寸`() {
        val tag = tagData(1, listOf("h1", "h2"), mapOf("h1" to 100L, "h2" to 200L))
        val (sizes, incomplete) = FilterEngine.collectCandidateSizes(setOf(1L), listOf(tag))
        assertEquals(setOf(100L, 200L), sizes)
        assertEquals(0, incomplete)
    }

    @Test
    fun `残缺身份计入缺口但不进候选集`() {
        // h1 有尺寸；h2 无记录；h3 尺寸 <= 0
        val tag = tagData(1, listOf("h1", "h2", "h3"), mapOf("h1" to 100L, "h3" to 0L))
        val (sizes, incomplete) = FilterEngine.collectCandidateSizes(setOf(1L), listOf(tag))
        assertEquals(setOf(100L), sizes)
        assertEquals(2, incomplete)
    }

    @Test
    fun `只统计集合内标签的身份`() {
        val inside = tagData(1, listOf("h1"), mapOf("h1" to 100L))
        val outside = tagData(2, listOf("h2", "h3"), emptyMap())
        val (sizes, incomplete) = FilterEngine.collectCandidateSizes(setOf(1L), listOf(inside, outside))
        assertEquals(setOf(100L), sizes)
        assertEquals(0, incomplete)
    }

    // ==================== SizeGate（预筛门） ====================

    @Test
    fun `候选集为空时门作废永不跳过`() {
        val gate = FilterEngine.SizeGate(emptySet(), complete = false)
        assertFalse(gate.canSkip(12345L))
    }

    @Test
    fun `尺寸不在候选集时跳过身份计算`() {
        val gate = FilterEngine.SizeGate(setOf(100L, 200L), complete = true)
        assertTrue(gate.canSkip(300L))
    }

    @Test
    fun `尺寸命中候选集时不跳过`() {
        val gate = FilterEngine.SizeGate(setOf(100L, 200L), complete = true)
        assertFalse(gate.canSkip(200L))
    }

    @Test
    fun `条目尺寸未知时保守不跳过`() {
        val gate = FilterEngine.SizeGate(setOf(100L), complete = true)
        assertFalse(gate.canSkip(0L))
    }

    // ==================== identityHitsTag（身份命中） ====================

    @Test
    fun `图片身份命中即通过且不看大小`() {
        val tag = tagData(1, listOf(imageHash), mapOf(imageHash to 100L))
        assertTrue(FilterEngine.identityHitsTag(tag, imageHash, itemSize = 999L))
    }

    @Test
    fun `图片身份不在标签里则不命中`() {
        val tag = tagData(1, listOf(imageHash))
        assertFalse(FilterEngine.identityHitsTag(tag, "c".repeat(64), itemSize = 100L))
    }

    @Test
    fun `视频身份需大小一致`() {
        val tag = tagData(1, listOf(videoHash), mapOf(videoHash to 100L))
        assertTrue(FilterEngine.identityHitsTag(tag, videoHash, itemSize = 100L))
        assertFalse(FilterEngine.identityHitsTag(tag, videoHash, itemSize = 101L))
    }

    @Test
    fun `视频未记录大小时保守通过`() {
        val tag = tagData(1, listOf(videoHash), emptyMap())
        assertTrue(FilterEngine.identityHitsTag(tag, videoHash, itemSize = 123L))
    }

    @Test
    fun `条目大小未知时视频身份保守通过`() {
        val tag = tagData(1, listOf(videoHash), mapOf(videoHash to 100L))
        assertTrue(FilterEngine.identityHitsTag(tag, videoHash, itemSize = 0L))
    }

    // ==================== suggestedCloudOf（疑似分区，阶段二 T6） ====================
    // 这些用例依赖 ImageItem.uri（Uri.parse / CloudUri），纯 JVM 下 android.net.Uri 未 mock，
    // 故放到 Robolectric（CloudSuspectedTest）验证判定逻辑。

}
