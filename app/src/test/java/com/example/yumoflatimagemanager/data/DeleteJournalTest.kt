package com.example.yumoflatimagemanager.data

import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 删除证据账本（ADR 0044）。
 *
 * 它的正确性直接决定"会不会误删本地文件"：漏记 → 该删的没删（云端残留，可接受）；
 * 记错 → 不该删的被删（不可逆，必须杜绝）。故这里逐条锁死读写/去重/隔离/TTL。
 */
@RunWith(RobolectricTestRunner::class)
class DeleteJournalTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    @Before
    fun setUp() {
        DeleteJournal.clearAll()
    }

    @After
    fun tearDown() {
        DeleteJournal.clearAll()
    }

    @Test
    fun `记录本地删除后可按路径查到`() {
        DeleteJournal.record("tags/tag_1.json", origin = Tomb.ORIGIN_LOCAL)

        val tombs = DeleteJournal.localTombs()

        assertThat(tombs).containsKey("tags/tag_1.json")
        assertThat(tombs["tags/tag_1.json"]!!.origin).isEqualTo(Tomb.ORIGIN_LOCAL)
    }

    @Test
    fun `本地与云端证据互不串味`() {
        DeleteJournal.record("tags/tag_1.json", origin = Tomb.ORIGIN_LOCAL)
        DeleteJournal.record("tags/tag_2.json", remoteId = "R2", origin = Tomb.ORIGIN_REMOTE)

        val local = DeleteJournal.localTombs()
        val remote = DeleteJournal.remoteTombs()

        assertThat(local.keys).containsExactly("tags/tag_1.json")
        assertThat(remote.keys).containsExactly("tags/tag_2.json")
        assertThat(remote["tags/tag_2.json"]!!.remoteId).isEqualTo("R2")
    }

    @Test
    fun `同路径同来源重复记录只留一条且刷新时间`() {
        DeleteJournal.record("tags/tag_1.json", origin = Tomb.ORIGIN_LOCAL)
        val first = DeleteJournal.localTombs()["tags/tag_1.json"]!!.deletedAt
        Thread.sleep(5)
        DeleteJournal.record("tags/tag_1.json", origin = Tomb.ORIGIN_LOCAL)

        val all = DeleteJournal.localTombs()
        assertThat(all).hasSize(1)
        assertThat(all["tags/tag_1.json"]!!.deletedAt).isAtLeast(first)
    }

    @Test
    fun `clear 只清指定来源 另一来源保留`() {
        DeleteJournal.record("tags/tag_1.json", origin = Tomb.ORIGIN_LOCAL)
        DeleteJournal.record("tags/tag_1.json", origin = Tomb.ORIGIN_REMOTE)

        DeleteJournal.clear("tags/tag_1.json", Tomb.ORIGIN_REMOTE)

        assertThat(DeleteJournal.remoteTombs()).isEmpty()
        assertThat(DeleteJournal.localTombs()).containsKey("tags/tag_1.json")
    }

    @Test
    fun `clear 不带来源时两种来源都清掉`() {
        DeleteJournal.record("tags/tag_1.json", origin = Tomb.ORIGIN_LOCAL)
        DeleteJournal.record("tags/tag_1.json", origin = Tomb.ORIGIN_REMOTE)

        DeleteJournal.clear("tags/tag_1.json")

        assertThat(DeleteJournal.localTombs()).isEmpty()
        assertThat(DeleteJournal.remoteTombs()).isEmpty()
    }

    @Test
    fun `过期证据被清理 未过期保留`() {
        DeleteJournal.record("tags/old.json", origin = Tomb.ORIGIN_LOCAL)

        // 用 0 的 now 相对"未来"看，所有记录都过期
        val removed = DeleteJournal.purgeExpired(now = System.currentTimeMillis() + 31L * 24 * 3600 * 1000)

        assertThat(removed).isEqualTo(1)
        assertThat(DeleteJournal.localTombs()).isEmpty()
    }

    @Test
    fun `未过期证据不被清理`() {
        DeleteJournal.record("tags/new.json", origin = Tomb.ORIGIN_LOCAL)

        val removed = DeleteJournal.purgeExpired()

        assertThat(removed).isEqualTo(0)
        assertThat(DeleteJournal.localTombs()).containsKey("tags/new.json")
    }

    @Test
    fun `账本文件损坏时按空账本处理不抛异常`() {
        ConfigManager.createConfigDirectory()
        ConfigManager.getConfigFile("sync_tombs.json").writeText("{ 这不是合法 JSON")

        assertThat(DeleteJournal.localTombs()).isEmpty()
    }

    @Test
    fun `空路径不记录`() {
        val ok = DeleteJournal.record("", origin = Tomb.ORIGIN_LOCAL)

        assertThat(ok).isFalse()
        assertThat(DeleteJournal.localTombs()).isEmpty()
    }

    @Test
    fun `证据落盘后可被新的读取读到（跨实例持久化）`() {
        DeleteJournal.record("tags/tag_7.json", origin = Tomb.ORIGIN_LOCAL)

        // 直接读磁盘确认真的写了
        val raw = ConfigManager.getConfigFile("sync_tombs.json").readText()

        assertThat(raw).contains("tags/tag_7.json")
        assertThat(raw).contains(Tomb.ORIGIN_LOCAL)
    }
}
