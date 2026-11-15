package com.example.yumoflatimagemanager.sync.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 云端删除的身份判定（ADR 0044 顺带修）。
 *
 * 旧实现只按文件名匹配：相册内同名不同图（改名、重导入、跨相册同名）会被误删。
 * 现在只要有 remoteId 就只认 id，名字退化为"没有 id 时的兜底"。
 */
class CloudDeleteByIdentityTest {

    private fun shouldDelete(
        childId: String,
        childName: String?,
        names: Set<String> = emptySet(),
        remoteIds: Set<String> = emptySet()
    ) = MediaCloudActions.shouldDeleteCloudChild(childId, childName, names, remoteIds)

    @Test
    fun `有 remoteId 时命中同 id 才删`() {
        assertThat(shouldDelete("R1", "a.jpg", names = setOf("a.jpg"), remoteIds = setOf("R1"))).isTrue()
    }

    @Test
    fun `有 remoteId 时同名不同 id 不删`() {
        // 核心回归：云端那条同名但 id 不同 = 另一张图，不能删
        assertThat(shouldDelete("R_OTHER", "a.jpg", names = setOf("a.jpg"), remoteIds = setOf("R1"))).isFalse()
    }

    @Test
    fun `有 remoteId 时名字不在名单但 id 命中 仍然删`() {
        // 用户改过名的图：名字对不上，但 id 是同一张，应该删
        assertThat(shouldDelete("R1", "renamed.jpg", names = setOf("old.jpg"), remoteIds = setOf("R1"))).isTrue()
    }

    @Test
    fun `完全没有 remoteId 时退回按名字匹配`() {
        assertThat(shouldDelete("R1", "a.jpg", names = setOf("a.jpg"), remoteIds = emptySet())).isTrue()
        assertThat(shouldDelete("R1", "b.jpg", names = setOf("a.jpg"), remoteIds = emptySet())).isFalse()
    }

    @Test
    fun `没有 remoteId 且云端项无名字 不删`() {
        assertThat(shouldDelete("R1", null, names = setOf("a.jpg"), remoteIds = emptySet())).isFalse()
    }

    @Test
    fun `多个 remoteId 任一命中即删`() {
        assertThat(shouldDelete("R2", "x.jpg", remoteIds = setOf("R1", "R2", "R3"))).isTrue()
        assertThat(shouldDelete("R9", "x.jpg", remoteIds = setOf("R1", "R2", "R3"))).isFalse()
    }
}
