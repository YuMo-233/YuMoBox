package com.example.yumoflatimagemanager.sync.engine

import com.example.yumoflatimagemanager.data.BaselineEntry
import com.example.yumoflatimagemanager.data.LocalFile
import com.example.yumoflatimagemanager.data.RemoteFile
import com.example.yumoflatimagemanager.data.SyncAction
import com.example.yumoflatimagemanager.data.Tomb
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 三方比对的全部分支覆盖（纯逻辑，无 IO）。
 *
 * 冲突回调统一用"本地较新则本地赢"的简化规则，具体时间戳策略由 SyncEngine 传入。
 */
class SyncPlannerTest {

    /** 冲突时永远让本地赢，便于断言冲突分支的走向。 */
    private val preferLocal = { _: String, _: LocalFile, _: RemoteFile -> true }
    /** 冲突时永远让云端赢。 */
    private val preferRemote = { _: String, _: LocalFile, _: RemoteFile -> false }

    private fun plan(
        local: Map<String, LocalFile> = emptyMap(),
        remote: Map<String, RemoteFile> = emptyMap(),
        baseline: Map<String, BaselineEntry> = emptyMap(),
        conflict: (String, LocalFile, RemoteFile) -> Boolean = preferLocal,
        localTombs: Map<String, Tomb> = emptyMap(),
        remoteTombs: Map<String, Tomb> = emptyMap()
    ) = SyncPlanner.plan(local, remote, baseline, conflict, localTombs, remoteTombs)

    @Test
    fun `全新本地文件且云端没有 应上传`() {
        val items = plan(local = mapOf("tags/tag_1.json" to LocalFile(10, 100)))
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.UPLOAD)
        assertThat(items[0].note).contains("新增本地")
    }

    @Test
    fun `全新云端文件本地没有 应下载`() {
        val items = plan(remote = mapOf("config/tag.json" to RemoteFile("id1", "etag1", 10, 100)))
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.DOWNLOAD)
        assertThat(items[0].remoteId).isEqualTo("id1")
    }

    /**
     * 无配置 App 首同步的核心回归：本地 config 缺失、云端存在、基线为空 → 必须下载（而不是把
     * 本地空默认上传覆盖云端）。这条约束着「清空本地配置后冷启动能从云端拉回」。
     */
    @Test
    fun `本地 config 缺失且云端存在 基线空 应下载`() {
        val items = plan(
            local = emptyMap(),
            remote = mapOf(
                "config/album.json" to RemoteFile("idA", "etagA", 741, 1_700_000_000_000),
                "config/security.json" to RemoteFile("idS", "etagS", 50, 1_700_000_000_000)
            ),
            baseline = emptyMap()
        )
        assertThat(items).hasSize(2)
        assertThat(items.map { it.action }).containsExactly(SyncAction.DOWNLOAD, SyncAction.DOWNLOAD)
        assertThat(items.first { it.relPath == "config/album.json" }.remoteId).isEqualTo("idA")
    }

    @Test
    fun `两端都在且都没相对基线变 应跳过`() {
        val items = plan(
            local = mapOf("config/tag.json" to LocalFile(10, 100)),
            remote = mapOf("config/tag.json" to RemoteFile("id1", "etag1", 10, 100)),
            baseline = mapOf("config/tag.json" to BaselineEntry(10, 100, "etag1", "id1"))
        )
        assertThat(items).isEmpty()
    }

    @Test
    fun `仅本地变 应上传`() {
        val items = plan(
            local = mapOf("config/tag.json" to LocalFile(20, 200)), // size/mtime 变了
            remote = mapOf("config/tag.json" to RemoteFile("id1", "etag1", 10, 100)),
            baseline = mapOf("config/tag.json" to BaselineEntry(10, 100, "etag1", "id1"))
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.UPLOAD)
        assertThat(items[0].remoteEtag).isEqualTo("etag1") // 带 eTag 做 If-Match
    }

    @Test
    fun `仅云端变 应下载`() {
        val items = plan(
            local = mapOf("config/tag.json" to LocalFile(10, 100)),
            remote = mapOf("config/tag.json" to RemoteFile("id1", "etag2", 10, 100)), // etag 变了
            baseline = mapOf("config/tag.json" to BaselineEntry(10, 100, "etag1", "id1"))
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.DOWNLOAD)
    }

    @Test
    fun `两端都变 冲突时本地赢则上传`() {
        val items = plan(
            local = mapOf("config/tag.json" to LocalFile(20, 200)),
            remote = mapOf("config/tag.json" to RemoteFile("id1", "etag2", 30, 300)),
            baseline = mapOf("config/tag.json" to BaselineEntry(10, 100, "etag1", "id1")),
            conflict = preferLocal
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.UPLOAD)
        assertThat(items[0].note).contains("冲突")
    }

    @Test
    fun `两端都变 冲突时云端赢则下载`() {
        val items = plan(
            local = mapOf("config/tag.json" to LocalFile(20, 200)),
            remote = mapOf("config/tag.json" to RemoteFile("id1", "etag2", 30, 300)),
            baseline = mapOf("config/tag.json" to BaselineEntry(10, 100, "etag1", "id1")),
            conflict = preferRemote
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.DOWNLOAD)
    }

    @Test
    fun `本地删除有证据 云端还在 应删云端`() {
        val items = plan(
            remote = mapOf("tags/tag_1.json" to RemoteFile("id1", "etag1", 10, 100)),
            baseline = mapOf("tags/tag_1.json" to BaselineEntry(10, 100, "etag1", "id1")),
            localTombs = mapOf("tags/tag_1.json" to Tomb("tags/tag_1.json", "id1", Tomb.ORIGIN_LOCAL, 1L))
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.DELETE_REMOTE)
        assertThat(items[0].remoteId).isEqualTo("id1")
    }

    @Test
    fun `本地删除无证据 云端还在 绝不删云端`() {
        // 基线有、本地没了但没有删除证据（系统文件管理器直删/存储暂时不可读）→ 不动云端
        val items = plan(
            remote = mapOf("tags/tag_1.json" to RemoteFile("id1", "etag1", 10, 100)),
            baseline = mapOf("tags/tag_1.json" to BaselineEntry(10, 100, "etag1", "id1"))
        )
        assertThat(items).isEmpty()
    }

    @Test
    fun `本地删除证据的 remoteId 与云端不符 应下载而非删云端`() {
        // 同路径在云端已是另一个文件，不能凭旧证据删它
        val items = plan(
            remote = mapOf("tags/tag_1.json" to RemoteFile("id2", "etag2", 10, 100)),
            baseline = mapOf("tags/tag_1.json" to BaselineEntry(10, 100, "etag1", "id1")),
            localTombs = mapOf("tags/tag_1.json" to Tomb("tags/tag_1.json", "id1", Tomb.ORIGIN_LOCAL, 1L))
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.DOWNLOAD)
    }

    @Test
    fun `云端删除有证据且本地未变 应删本地`() {
        val items = plan(
            local = mapOf("tags/tag_1.json" to LocalFile(10, 100)),
            baseline = mapOf("tags/tag_1.json" to BaselineEntry(10, 100, "etag1", "id1")),
            remoteTombs = mapOf("tags/tag_1.json" to Tomb("tags/tag_1.json", "id1", Tomb.ORIGIN_REMOTE, 1L))
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.DELETE_LOCAL)
        assertThat(items[0].localSize).isEqualTo(10)
        assertThat(items[0].localMtime).isEqualTo(100)
    }

    @Test
    fun `云端删除有证据但本地已被改写 ID复用 应上传而非删本地`() {
        // 核心回归：删掉最大 id 的标签后新建 → 复用同一路径。云端那份确实被删了（有证据），
        // 但本地这份是**新内容**（size/mtime 与基线不符），绝不能删，应上传。
        val items = plan(
            local = mapOf("tags/tag_5.json" to LocalFile(999, 888)),
            baseline = mapOf("tags/tag_5.json" to BaselineEntry(10, 100, "etag1", "id1")),
            remoteTombs = mapOf("tags/tag_5.json" to Tomb("tags/tag_5.json", "id1", Tomb.ORIGIN_REMOTE, 1L))
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.UPLOAD)
    }

    @Test
    fun `云端缺失且无删除证据 应上传而非删本地 核心回归`() {
        // 用户报的原场景：新建标签 → 立刻同步。首轮上传成功、基线已写；
        // 第二轮云端清单还没有它（索引延迟），此时**没有删除证据** → 必须上传，不能删。
        val items = plan(
            local = mapOf("tags/tag_7.json" to LocalFile(50, 500)),
            baseline = mapOf("tags/tag_7.json" to BaselineEntry(50, 500, "etag7", "id7"))
        )
        assertThat(items).hasSize(1)
        assertThat(items[0].action).isEqualTo(SyncAction.UPLOAD)
        assertThat(items[0].note).contains("无删除证据")
    }

    @Test
    fun `没有基线时不会误判删除`() {
        // 本地有、云端没有、基线也没有 → 新增上传，绝不能当成"云端删了→删本地"
        val items = plan(local = mapOf("tags/tag_9.json" to LocalFile(10, 100)))
        assertThat(items[0].action).isEqualTo(SyncAction.UPLOAD)
    }

    @Test
    fun `冲突默认规则 本地较新则本地赢`() {
        assertThat(SyncPlanner.preferLocalOnConflict(localMtime = 200, remoteMtime = 100)).isTrue()
    }

    @Test
    fun `冲突默认规则 云端较新则云端赢`() {
        assertThat(SyncPlanner.preferLocalOnConflict(localMtime = 100, remoteMtime = 200)).isFalse()
    }

    @Test
    fun `冲突默认规则 时间相等时本地赢（避免横跳）`() {
        assertThat(SyncPlanner.preferLocalOnConflict(localMtime = 100, remoteMtime = 100)).isTrue()
    }

    @Test
    fun `两端都变且本地较新 用真实规则应上传`() {
        val items = SyncPlanner.plan(
            local = mapOf("config/tag.json" to LocalFile(20, 200)),
            remote = mapOf("config/tag.json" to RemoteFile("id1", "etag2", 30, 100)),
            baseline = mapOf("config/tag.json" to BaselineEntry(10, 50, "etag1", "id1")),
            conflictPreferLocal = { _, l, r -> SyncPlanner.preferLocalOnConflict(l.mtime, r.mtime) }
        )
        assertThat(items.single().action).isEqualTo(SyncAction.UPLOAD)
    }

    @Test
    fun `两端都变且云端较新 用真实规则应下载`() {
        val items = SyncPlanner.plan(
            local = mapOf("config/tag.json" to LocalFile(20, 200)),
            remote = mapOf("config/tag.json" to RemoteFile("id1", "etag2", 30, 300)),
            baseline = mapOf("config/tag.json" to BaselineEntry(10, 50, "etag1", "id1")),
            conflictPreferLocal = { _, l, r -> SyncPlanner.preferLocalOnConflict(l.mtime, r.mtime) }
        )
        assertThat(items.single().action).isEqualTo(SyncAction.DOWNLOAD)
    }

    @Test
    fun `多个文件混合场景 计划项完整且有序`() {
        val items = plan(
            local = mapOf(
                "config/tag.json" to LocalFile(20, 200),   // 仅本地变 → 上传
                "tags/tag_2.json" to LocalFile(5, 50)      // 两边都没有基线 → 上传
            ),
            remote = mapOf(
                "config/tag.json" to RemoteFile("id1", "etag1", 10, 100),
                "tags/tag_1.json" to RemoteFile("id2", "etag2", 7, 70) // 云端新 → 下载
            ),
            baseline = mapOf("config/tag.json" to BaselineEntry(10, 100, "etag1", "id1"))
        )
        assertThat(items.map { it.action }).containsExactly(
            SyncAction.UPLOAD, SyncAction.DOWNLOAD, SyncAction.UPLOAD
        )
        // 路径有序（toSortedSet）
        assertThat(items.map { it.relPath })
            .containsExactly("config/tag.json", "tags/tag_1.json", "tags/tag_2.json")
            .inOrder()
    }
}
