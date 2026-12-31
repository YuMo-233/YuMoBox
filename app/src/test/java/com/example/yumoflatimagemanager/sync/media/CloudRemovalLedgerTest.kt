package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CloudRemovalLedgerTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val a = CloudAccount("owner/a", CloudProvider.ONEDRIVE, "home-a")
    private val b = CloudAccount("owner", CloudProvider.ONEDRIVE, "home-b")
    private val ledger = CloudRemovalLedger

    @Before fun setUp() {
        CloudStore(context).use { store ->
            assertThat(store.insertAccount(a)).isTrue()
            assertThat(store.insertAccount(b)).isTrue()
        }
    }

    @Test fun `重试只认原账号原目录和冻结的版本，失败后保留范围`() {
        assertThat(ledger.requestDelete(a.id, "d", mapOf("r/1" to "ver:1"))).isTrue()
        assertThat(ledger.blocksDownload(a.id, "d", "r/1")).isTrue()
        assertThat(ledger.blocksDownload(b.id, "a/d", "r/1")).isFalse()
        assertThat(ledger.blocksDownload(a.id, "d", "r/2")).isFalse()
        assertThat(ledger.wasDeleted(a.id, "d", "r/1")).isFalse()
        assertThat(ledger.requestDelete(a.id, "d", mapOf("r/1" to "v2"))).isFalse()
        assertThat(ledger.confirmDeleted(a.id, "d", "r/1", "v2")).isFalse()
        assertThat(ledger.pending()).containsExactly(CloudRemovalLedger.Pending(a.id, "d", "r/1", "ver:1", false))
        assertThat(ledger.confirmDeleted(a.id, "d", "r/1", "ver:1")).isTrue()
        assertThat(ledger.pending()).isEmpty()
        assertThat(ledger.wasDeleted(a.id, "d", "r/1")).isTrue()
        assertThat(ledger.wasDeleted(b.id, "d", "r/1")).isFalse()
    }

    @Test fun `取消接入一端失败不会被普通重试降级`() {
        val versions = mapOf("x" to "a", "y" to "b")
        assertThat(ledger.requestDelete(a.id, "d", versions, requiresLocal = true)).isTrue()
        assertThat(ledger.confirmDeleted(a.id, "d", "x", "a")).isTrue()
        assertThat(ledger.requestDelete(a.id, "d", versions)).isTrue()
        assertThat(ledger.pending()).containsExactly(CloudRemovalLedger.Pending(a.id, "d", "y", "b", true))
        assertThat(ledger.release(a.id, "d", "y")).isFalse()
        assertThat(ledger.clearRelease(a.id, "d", "y")).isTrue()
        assertThat(ledger.isDeleting(a.id, "d", "y")).isTrue()
    }

    @Test fun `单张释放仅拦截自动回拉，手动下载可解除`() {
        assertThat(ledger.release(a.id, "d", "x")).isTrue()
        assertThat(ledger.blocksDownload(a.id, "d", "x")).isTrue()
        assertThat(ledger.isDeleting(a.id, "d", "x")).isFalse()
        assertThat(ledger.blocksDownload(b.id, "d", "x")).isFalse()
        assertThat(ledger.blocksDownload(a.id, "d", "y")).isFalse()
        assertThat(ledger.clearRelease(a.id, "d", "x")).isTrue()
        assertThat(ledger.blocksDownload(a.id, "d", "x")).isFalse()
    }

    @Test fun `删除范围跟随文件移动但不跟随重名新文件`() {
        val original = File(context.cacheDir, "a.jpg").apply { writeText("old") }
        val hidden = File(context.cacheDir, "moved.jpg")
        val identity = checkNotNull(ledger.fileIdentity(original))
        assertThat(ledger.requestDelete(a.id, "d", emptyMap(), setOf(identity))).isTrue()
        assertThat(original.renameTo(hidden)).isTrue()
        original.writeText("new")
        assertThat(ledger.blocksUpload(a.id, "d", hidden)).isTrue()
        assertThat(ledger.blocksUpload(a.id, "d", original)).isFalse()
        assertThat(ledger.blocksUpload(b.id, "d", hidden)).isFalse()
    }

    @Test fun `版本缺失时整批拒绝且不写半份记录`() {
        assertThat(ledger.requestDelete(a.id, "d", mapOf("x" to "v", "y" to ""))).isFalse()
        assertThat(ledger.requestDelete(a.id, "d", mapOf("x" to "*"))).isFalse()
        assertThat(ledger.pending()).isEmpty()
    }
}
