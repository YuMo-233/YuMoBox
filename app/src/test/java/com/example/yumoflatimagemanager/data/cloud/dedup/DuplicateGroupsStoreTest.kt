package com.example.yumoflatimagemanager.data.cloud.dedup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Item 406 阶段 A：`duplicate_groups` 落库读回（Robolectric）。
 *
 * 覆盖：replaceAll 写新清旧、幂等（重复跑行数不翻倍）、清成空列表会清掉旧行、
 * 不触碰其他表（cloud_accounts 行数不变）。
 */
@RunWith(RobolectricTestRunner::class)
class DuplicateGroupsStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val dbName = "cloud_dedup_store_test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun sampleSuggestions(): List<DuplicateSuggestion> {
        val image = DuplicateSuggestion(
            scope = DuplicateScope.IMAGE,
            confidence = DuplicateConfidence.CONFIRMED,
            hitRate = 1.0,
            members = listOf(
                DuplicateMember("acc1", "albA", "相册A", "r1", "1.jpg", 1000L),
                DuplicateMember("acc2", "albB", "相册B", "r1", "1.jpg", 1000L)
            ),
            key = "image|pixel-sha256-v1|h1|1000",
            id = "dup-image-1"
        )
        val album = DuplicateSuggestion(
            scope = DuplicateScope.ALBUM,
            confidence = DuplicateConfidence.HINT,
            hitRate = 0.6,
            members = listOf(
                DuplicateMember("acc1", "albA", "相册A", "r1", "1.jpg", 1000L),
                DuplicateMember("acc2", "albB", "相册B", "r1", "1.jpg", 1000L),
                DuplicateMember("acc2", "albB", "相册B", "r2", "2.jpg", 2000L)
            ),
            key = "album|acc1|albA~acc2|albB",
            id = "dup-album-1"
        )
        val suspect = DuplicateSuggestion(
            scope = DuplicateScope.ALBUM,
            confidence = DuplicateConfidence.SUSPECT,
            hitRate = 0.0,
            members = listOf(
                DuplicateMember("acc1", "albC", "相册C", "r9", "9.jpg", 3000L),
                DuplicateMember("acc2", "albD", "相册D", "r9", "9.jpg", 3000L)
            ),
            key = "album|acc1|albC~acc2|albD",
            id = "dup-album-2"
        )
        return listOf(image, album, suspect)
    }

    @Test
    fun `replaceAll 写入并读回`() {
        val written = DuplicateGroupsStore.replaceAll(context, sampleSuggestions(), 12345L, dbName)

        assertThat(written).isEqualTo(3)
        val store = CloudStore(context, dbName)
        try {
            val rows = store.duplicateGroups()
            assertThat(rows).hasSize(3)
            val byId = rows.associateBy { it.id }
            assertThat(byId.keys).containsExactly("dup-image-1", "dup-album-1", "dup-album-2")
            assertThat(byId.getValue("dup-image-1").key).isEqualTo("image|pixel-sha256-v1|h1|1000")
            assertThat(byId.getValue("dup-image-1").status).isEqualTo("CONFIRMED")
            assertThat(byId.getValue("dup-image-1").createdAt).isEqualTo(12345L)
            assertThat(byId.getValue("dup-album-1").status).isEqualTo("HINT")
            assertThat(byId.getValue("dup-album-2").status).isEqualTo("SUSPECT")
            assertThat(DuplicateGroupsStore.decodeMembers(byId.getValue("dup-album-1").memberLandingIds))
                .containsExactlyElementsIn(sampleSuggestions()[1].members)
        } finally {
            store.close()
        }
    }

    @Test
    fun `replaceAll 重复跑幂等且只留一批`() {
        DuplicateGroupsStore.replaceAll(context, sampleSuggestions(), 1L, dbName)
        DuplicateGroupsStore.replaceAll(context, sampleSuggestions(), 2L, dbName)

        val store = CloudStore(context, dbName)
        try {
            val rows = store.duplicateGroups()
            assertThat(rows).hasSize(3)
            assertThat(rows.map { it.id }.toSet()).hasSize(3)
            assertThat(rows.all { it.createdAt == 2L }).isTrue()
        } finally {
            store.close()
        }
    }

    @Test
    fun `replaceAll 空列表清掉旧行`() {
        DuplicateGroupsStore.replaceAll(context, sampleSuggestions(), 1L, dbName)
        DuplicateGroupsStore.replaceAll(context, emptyList(), 2L, dbName)

        val store = CloudStore(context, dbName)
        try {
            assertThat(store.duplicateGroups()).isEmpty()
        } finally {
            store.close()
        }
    }

    @Test
    fun `replaceAll 不触碰其他表`() {
        val store = CloudStore(context, dbName)
        try {
            store.insertAccount(
                CloudAccount(
                    id = "acc1",
                    provider = CloudProvider.ONEDRIVE,
                    providerAccountId = "home1"
                )
            )
        } finally {
            store.close()
        }

        DuplicateGroupsStore.replaceAll(context, sampleSuggestions(), 1L, dbName)
        DuplicateGroupsStore.replaceAll(context, emptyList(), 2L, dbName)

        val store2 = CloudStore(context, dbName)
        try {
            assertThat(store2.duplicateGroups()).isEmpty()
            // 账号行不受影响（只删 duplicate_groups 自己的行）。
            assertThat(store2.accounts().size).isEqualTo(1)
        } finally {
            store2.close()
        }
    }
}
