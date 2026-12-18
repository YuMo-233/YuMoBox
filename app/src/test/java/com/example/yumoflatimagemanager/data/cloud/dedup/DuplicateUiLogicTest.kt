package com.example.yumoflatimagemanager.data.cloud.dedup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.data.cloud.hashmap.CLOUD_HASH_KIND_PIXEL_SHA256_V1
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapEntry
import com.example.yumoflatimagemanager.ui.cloud.DuplicateDeleteChoice
import com.example.yumoflatimagemanager.ui.cloud.DuplicateUiLogic
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Item 406 阶段 B：去重提示 / 删除确认（D9）纯逻辑 + scan 纯拼装 + Robolectric 落库。
 */
@RunWith(RobolectricTestRunner::class)
class DuplicateUiLogicTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val dbName = "cloud_dedup_ui_test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun `首次提示三态`() {
        // 有建议且没弹过 → 弹
        assertThat(DuplicateUiLogic.shouldShowFirstHint(true, false)).isTrue()
        // 弹过 → 永不主动再弹
        assertThat(DuplicateUiLogic.shouldShowFirstHint(true, true)).isFalse()
        // 没有建议 → 不弹
        assertThat(DuplicateUiLogic.shouldShowFirstHint(false, false)).isFalse()
        assertThat(DuplicateUiLogic.shouldShowFirstHint(false, true)).isFalse()
    }

    @Test
    fun `默认删是只删这一份`() {
        assertThat(DuplicateUiLogic.defaultDeleteChoice()).isEqualTo(DuplicateDeleteChoice.ONLY_THIS)
    }

    @Test
    fun `CONFIRMED 才给都删`() {
        assertThat(DuplicateUiLogic.deleteScopeOptions(DuplicateConfidence.CONFIRMED))
            .containsExactly(DuplicateDeleteChoice.ONLY_THIS, DuplicateDeleteChoice.BOTH).inOrder()
        assertThat(DuplicateUiLogic.deleteScopeOptions(DuplicateConfidence.HINT))
            .containsExactly(DuplicateDeleteChoice.ONLY_THIS)
        assertThat(DuplicateUiLogic.deleteScopeOptions(DuplicateConfidence.SUSPECT))
            .containsExactly(DuplicateDeleteChoice.ONLY_THIS)
        assertThat(DuplicateUiLogic.deleteScopeOptions(null))
            .containsExactly(DuplicateDeleteChoice.ONLY_THIS)
    }

    @Test
    fun `提示文案带组数且声明不自动删`() {
        val msg = DuplicateUiLogic.firstHintMessage(3)
        assertThat(msg).contains("3")
        assertThat(msg).contains("组重复")
        assertThat(msg).contains("不自动删")
    }

    @Test
    fun `另一份文案指向另一个相册`() {
        val a = DuplicateMember("acc1", "albA", "相册A", "r1", "1.jpg", 10L)
        val b = DuplicateMember("acc2", "albB", "相册B", "r2", "1.jpg", 10L)
        assertThat(DuplicateUiLogic.partnerText(a, listOf(a, b))).isEqualTo("另一份在 相册B")
        assertThat(DuplicateUiLogic.partnerText(b, listOf(a, b))).isEqualTo("另一份在 相册A")
        assertThat(DuplicateUiLogic.partnerText(a, listOf(a))).isNull()
    }

    private val VIDEO_IMG = CachedCloudImage(remoteId = "r2", name = "2.mp4", size = 200L).also { it.isVideo = true }

    @Test
    fun `buildAlbums 跳过视频与空 remoteId`() {
        val album = CachedCloudAlbum(
            cloudDriveId = "driveA",
            name = "相册A",
            childCount = 3,
            images = mutableListOf(
                CachedCloudImage(remoteId = "r1", name = "1.jpg", size = 100L),
                VIDEO_IMG,
                CachedCloudImage(remoteId = "", name = "3.jpg", size = 300L)
            )
        )
        val state = MediaSyncStateFile(
            lastCloudScanAt = 1L,
            albums = mutableMapOf("albA" to album)
        )
        val albums = DuplicateScan.buildAlbums("acc1", state)
        assertThat(albums).hasSize(1)
        assertThat(albums[0].accountId).isEqualTo("acc1")
        assertThat(albums[0].albumId).isEqualTo("albA")
        assertThat(albums[0].albumName).isEqualTo("相册A")
        assertThat(albums[0].images.map { it.remoteId }).containsExactly("r1")
        assertThat(albums[0].images[0].sizeBytes).isEqualTo(100L)
    }

    @Test
    fun `hashResolver 只认 pixel-sha256-v1 且非空白`() {
        val entries = mapOf(
            "acc1" to mapOf(
                "r1" to CloudHashMapEntry(hash = "h1", hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1, sizeBytes = 1L, updatedAt = 1L),
                "r2" to CloudHashMapEntry(hash = "h2", hashKind = "sha256-full", sizeBytes = 1L, updatedAt = 1L),
                "r3" to CloudHashMapEntry(hash = "   ", hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1, sizeBytes = 1L, updatedAt = 1L)
            )
        )
        val resolver = DuplicateScan.hashResolverFor(entries)
        assertThat(resolver("acc1", "r1")).isEqualTo(Pair("h1", CLOUD_HASH_KIND_PIXEL_SHA256_V1))
        assertThat(resolver("acc1", "r2")).isNull()
        assertThat(resolver("acc1", "r3")).isNull()
        assertThat(resolver("acc1", "missing")).isNull()
        assertThat(resolver("accX", "r1")).isNull()
    }

    @Test
    fun `scan 拼装后判定并落库`() {
        val state = MediaSyncStateFile(
            lastCloudScanAt = 1L,
            albums = mutableMapOf(
                "albA" to CachedCloudAlbum(
                    cloudDriveId = "driveA",
                    name = "相册A",
                    images = mutableListOf(CachedCloudImage(remoteId = "r1", name = "1.jpg", size = 100L))
                ),
                "albB" to CachedCloudAlbum(
                    cloudDriveId = "driveB",
                    name = "相册B",
                    images = mutableListOf(CachedCloudImage(remoteId = "r2", name = "1.jpg", size = 100L))
                )
            )
        )
        val albums = DuplicateScan.buildAlbums("acc1", state)
        val resolver = DuplicateScan.hashResolverFor(
            mapOf("acc1" to mapOf(
                "r1" to CloudHashMapEntry(hash = "same", hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1, sizeBytes = 100L, updatedAt = 1L),
                "r2" to CloudHashMapEntry(hash = "same", hashKind = CLOUD_HASH_KIND_PIXEL_SHA256_V1, sizeBytes = 100L, updatedAt = 1L)
            ))
        )
        val suggestions = DuplicateDetection.detect(albums, resolver)
        // 同一对（同 hash 同 size 同相册对）：图片级 + 相册级各出一条 CONFIRMED（阶段 A 口径，本阶段不改）。
        val image = suggestions.first { it.scope == DuplicateScope.IMAGE }
        val albumLevel = suggestions.first { it.scope == DuplicateScope.ALBUM }
        assertThat(image.confidence).isEqualTo(DuplicateConfidence.CONFIRMED)
        assertThat(image.members).hasSize(2)
        assertThat(albumLevel.confidence).isEqualTo(DuplicateConfidence.CONFIRMED)
        assertThat(albumLevel.members).hasSize(2)

        val written = DuplicateGroupsStore.replaceAll(context, suggestions, 42L, dbName)
        assertThat(written).isEqualTo(suggestions.size)
        val store = CloudStore(context, dbName)
        try {
            val rows = store.duplicateGroups()
            assertThat(rows).hasSize(suggestions.size)
            val imageRow = rows.first { it.key.startsWith("image|") }
            assertThat(imageRow.status).isEqualTo("CONFIRMED")
            val members = DuplicateGroupsStore.decodeMembers(imageRow.memberLandingIds)
            assertThat(members.map { it.albumId }).containsExactly("albA", "albB")
        } finally {
            store.close()
        }
    }
}

