package com.example.yumoflatimagemanager.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapStore
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapSyncRegistry
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Item 404 阶段 2e：标签路径对云图 URI 查本地映射表取哈希，不下载、不刷新。 */
@RunWith(RobolectricTestRunner::class)
class TagRepositoryCloudHashTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private lateinit var ctx: Context
    private lateinit var repo: FileTagRepositoryImpl

    private val hashMapDir: File get() = File(ctx.filesDir, "cloud_hash_map")

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        CloudHashMapSyncRegistry.clearForTest()
        TagFileManager.clearCache()
        hashMapDir.deleteRecursively()
        TagFileManager.createTagsDirectory()
        repo = FileTagRepositoryImpl(AppDatabase.get(ctx).tagDao(), ctx)
    }

    @After
    fun tearDown() {
        CloudHashMapSyncRegistry.clearForTest()
        TagFileManager.clearCache()
        hashMapDir.deleteRecursively()
    }

    private fun tag(id: Long, name: String = "云图") = TagData(id = id, name = name)

    @Test
    fun `旧格式云图加标签命中映射表并写入 cloudId 槽`() = runBlocking<Unit> {
        CloudHashMapStore(CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID, hashMapDir)
            .recordUpload("rid-1", "hash-1", 123L)
        val tagId = 11L
        repo.writeTagData(tag(tagId))

        val added = repo.addTagToMedia("yumocloud://rid-1", tagId)

        assertThat(added).isTrue()
        val saved = TagFileManager.readTag(tagId, forceRefresh = true)!!
        assertThat(saved.imageHashes).contains("hash-1")
        assertThat(saved.images.getValue("hash-1").cloudId).isEqualTo("yumocloud://rid-1")

        repo.removeTagFromMedia("yumocloud://rid-1", tagId)
        val afterRemove = TagFileManager.readTag(tagId, forceRefresh = true)!!
        assertThat(afterRemove.imageHashes).doesNotContain("hash-1")
    }

    @Test
    fun `批量加标签命中云图 URI 的映射表哈希且不刷新`() = runBlocking<Unit> {
        val uri = "yumocloud://onedrive/accA/rid-2"
        CloudHashMapStore("accA", hashMapDir).recordUpload("rid-2", "hash-batch", 10L)
        val tagId = 12L
        repo.writeTagData(tag(tagId))

        val results = repo.addTagToMediaBatch(listOf(uri), tagId)

        assertThat(results).containsExactly(true)
        val saved = TagFileManager.readTag(tagId, forceRefresh = true)!!
        assertThat(saved.imageHashes).contains("hash-batch")
        assertThat(saved.images.getValue("hash-batch").cloudId).isEqualTo(uri)
        assertThat(CloudHashMapSyncRegistry.forAccount(ctx, "accA")!!.lastRefreshOk).isFalse()
    }

    @Test
    fun `removeAllTagsFromMedia 命中云图映射表哈希`() = runBlocking<Unit> {
        CloudHashMapStore(CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID, hashMapDir)
            .recordUpload("rid-3", "hash-3", 10L)
        val tagId = 13L
        repo.writeTagData(tag(tagId))
        assertThat(repo.addTagToMedia("yumocloud://rid-3", tagId)).isTrue()

        repo.removeAllTagsFromMedia("yumocloud://rid-3")

        val after = TagFileManager.readTag(tagId, forceRefresh = true)!!
        assertThat(after.imageHashes).doesNotContain("hash-3")
    }
}
