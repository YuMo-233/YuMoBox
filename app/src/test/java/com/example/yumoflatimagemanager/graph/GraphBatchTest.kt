package com.example.yumoflatimagemanager.graph

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * `$batch` 纯逻辑回归：切批上限 20、响应按 id 归位（Graph 不保证响应顺序）。
 */
class GraphBatchTest {

    @Test
    fun `20 个以内不切`() {
        val chunks = GraphBatch.chunk((1..20).toList())
        assertThat(chunks).hasSize(1)
        assertThat(chunks[0]).hasSize(20)
    }

    @Test
    fun `21 个切成 20 加 1`() {
        val chunks = GraphBatch.chunk((1..21).toList())
        assertThat(chunks.map { it.size }).isEqualTo(listOf(20, 1))
        // 顺序保持
        assertThat(chunks.flatten()).isEqualTo((1..21).toList())
    }

    @Test
    fun `41 个切成 20 20 1`() {
        assertThat(GraphBatch.chunk((1..41).toList()).map { it.size }).isEqualTo(listOf(20, 20, 1))
    }

    @Test
    fun `空输入不切`() {
        assertThat(GraphBatch.chunk(emptyList<Int>())).isEmpty()
    }

    @Test
    fun `响应乱序也能按 id 正确归位`() {
        val responses = listOf(
            BatchSubResponseDto(id = "c", status = 201),
            BatchSubResponseDto(id = "a", status = 200),
            BatchSubResponseDto(id = "b", status = 429)
        )
        val map = GraphBatch.correlate(responses)
        assertThat(map["a"]?.status).isEqualTo(200)
        assertThat(map["b"]?.status).isEqualTo(429)
        assertThat(map["c"]?.status).isEqualTo(201)
    }

    @Test
    fun `缺 id 的响应被丢弃`() {
        val responses = listOf(
            BatchSubResponseDto(id = null, status = 200),
            BatchSubResponseDto(id = "x", status = 200)
        )
        val map = GraphBatch.correlate(responses)
        assertThat(map.keys).containsExactly("x")
    }
}