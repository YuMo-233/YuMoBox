package com.example.yumoflatimagemanager.sync.engine

import com.example.yumoflatimagemanager.data.Tomb
import com.example.yumoflatimagemanager.graph.DeletedFacet
import com.example.yumoflatimagemanager.graph.DriveItemDto
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * delta 删除事件提取（ADR 0044 的证据来源）。
 *
 * 这一步决定"云端到底删了什么"。多提取 → 误删本地；漏提取 → 云端删除不同步。
 * 纯函数，无网络，可在这里把所有过滤条件锁死。
 */
class RemoteDeletionTombsTest {

    private val idToPath = mapOf(
        "R1" to "tags/tag_1.json",
        "R2" to "config/tag.json"
    )

    private fun deleted(id: String?) =
        DriveItemDto(id = id, deleted = DeletedFacet(state = "deleted"))

    private fun file(id: String?, name: String) =
        DriveItemDto(id = id, name = name, deleted = null)

    @Test
    fun `删除项命中基线 产出对应墓碑`() {
        val tombs = SyncEngine.remoteDeletionTombs(listOf(deleted("R1")), idToPath)

        assertThat(tombs).hasSize(1)
        assertThat(tombs[0].relPath).isEqualTo("tags/tag_1.json")
        assertThat(tombs[0].remoteId).isEqualTo("R1")
        assertThat(tombs[0].origin).isEqualTo(Tomb.ORIGIN_REMOTE)
    }

    @Test
    fun `未删除的项不产出墓碑`() {
        // delta 也会返回新增/更新的项，它们不是删除事件
        val tombs = SyncEngine.remoteDeletionTombs(listOf(file("R1", "tag_1.json")), idToPath)

        assertThat(tombs).isEmpty()
    }

    @Test
    fun `删除项但基线里没有对应 id 忽略`() {
        // 说明这条删除在本轮之前就已同步完成，不需要再处理
        val tombs = SyncEngine.remoteDeletionTombs(listOf(deleted("R_UNKNOWN")), idToPath)

        assertThat(tombs).isEmpty()
    }

    @Test
    fun `删除项没有 id 忽略`() {
        val tombs = SyncEngine.remoteDeletionTombs(listOf(deleted(null)), idToPath)

        assertThat(tombs).isEmpty()
    }

    @Test
    fun `混合批次只提取删除项`() {
        val items = listOf(
            file("R1", "tag_1.json"),        // 更新，不是删除
            deleted("R2"),                   // 删除，命中
            deleted("R9"),                   // 删除，基线没有
            file("R3", "other.json")         // 新增
        )

        val tombs = SyncEngine.remoteDeletionTombs(items, idToPath)

        assertThat(tombs.map { it.relPath }).containsExactly("config/tag.json")
    }

    @Test
    fun `空批次产出空列表`() {
        assertThat(SyncEngine.remoteDeletionTombs(emptyList(), idToPath)).isEmpty()
    }

    @Test
    fun `同 id 多条删除项 各自产出`() {
        // 极端情况：Graph 重复返回同一条删除
        val tombs = SyncEngine.remoteDeletionTombs(listOf(deleted("R1"), deleted("R1")), idToPath)

        assertThat(tombs).hasSize(2)
        assertThat(tombs.map { it.relPath }.toSet()).containsExactly("tags/tag_1.json")
    }
}
