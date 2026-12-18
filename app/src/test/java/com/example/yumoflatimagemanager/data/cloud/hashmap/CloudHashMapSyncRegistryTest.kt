package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Item 404 阶段 2g：登出 / 删账号清掉本机哈希表缓存。 */
@RunWith(RobolectricTestRunner::class)
class CloudHashMapSyncRegistryTest {

    private val accountId = "acc-clean"

    @After
    fun tearDown() {
        CloudHashMapSyncRegistry.clearForTest()
    }

    private fun storeDir(context: Context) = File(context.filesDir, "cloud_hash_map")

    @Test
    fun `clearAccount 无缓存实例时直接删文件`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        CloudHashMapStore(accountId, storeDir(context)).recordUpload("r1", "h1", 12L, updatedAt = 1L)
        val file = File(storeDir(context), "$accountId.json")
        assertTrue(file.exists())

        CloudHashMapSyncRegistry.clearAccount(context, accountId)

        assertFalse(file.exists())
        assertThat(CloudHashMapSyncRegistry.forAccount(context, accountId)?.snapshot()?.entries).isEmpty()
    }

    @Test
    fun `clearAccount 缓存里有实例时也删文件并清空快照`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val sync = CloudHashMapSyncRegistry.forAccount(context, accountId)
            ?: throw AssertionError("registry 没返回实例")
        sync.recordUpload("r1", "h1", 12L, updatedAt = 1L)
        val file = File(storeDir(context), "$accountId.json")
        assertTrue(file.exists())

        CloudHashMapSyncRegistry.clearAccount(context, accountId)

        assertFalse(file.exists())
        assertThat(sync.snapshot().entries).isEmpty()
    }
}
