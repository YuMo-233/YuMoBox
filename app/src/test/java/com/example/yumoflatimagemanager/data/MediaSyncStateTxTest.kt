package com.example.yumoflatimagemanager.data

import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import java.io.File

/**
 * 媒体同步状态的**字段级事务**与接入进度持久化（bug④：传一半被杀被当成功）。
 *
 * 关键不变量：写入方各改各的字段，绝不互相覆盖——否则"接入进度"会被"云端清单刷新"抹掉，
 * 重启后又被判成已接入成功。另外新字段对旧 JSON 必须向后兼容（缺字段读成默认空）。
 */
@RunWith(RobolectricTestRunner::class)
class MediaSyncStateTxTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    @Before
    fun setup() {
        ConfigManager.createConfigDirectory()
        ReflectionHelpers.setStaticField(MsalAuthManager::class.java, "defaultAccountId", "acct")
    }

    private fun stateFile(): File =
        File(ConfigManager.getConfigRootDirectory(), "media_sync_state.json")

    @Test
    fun `接入进度与清单刷新互不覆盖`() {
        // 1) 接入器写"接入中"
        ConfigManager.markAttachUploading("albumX", total = 20, done = 0)
        // 2) 清单刷新写 albums/deltaLink（模拟 Inventory 的整份写，走事务只改清单字段）
        ConfigManager.updateMediaSyncState { st ->
            st.albums["F1"] = CachedCloudAlbum(cloudDriveId = "F1", name = "albumX")
            st.deltaLink = "link"
        }
        // 3) 两边都在：进度没被清单覆盖，清单也没被进度覆盖
        val st = ConfigManager.readMediaSyncState()
        assertNotNull("接入进度不应被清单刷新抹掉", st.pendingAttach["albumX"])
        assertEquals(20, st.pendingAttach["albumX"]!!.total)
        assertEquals("F1", st.albums["F1"]?.cloudDriveId)
        assertEquals("link", st.deltaLink)
    }

    @Test
    fun `进度推进与完成清理`() {
        ConfigManager.markAttachUploading("a", total = 50, done = 0)
        ConfigManager.updateAttachProgress("a", 20)
        assertEquals(20, ConfigManager.readPendingAttach()["a"]!!.done)
        assertEquals(PendingAttach.PHASE_UPLOADING, ConfigManager.readPendingAttach()["a"]!!.phase)

        ConfigManager.pauseAttach("a", 23)
        val paused = ConfigManager.readPendingAttach()["a"]!!
        assertEquals(PendingAttach.PHASE_PAUSED, paused.phase)
        assertEquals("暂停要保留已完成张数供 UI 显示", 23, paused.done)

        ConfigManager.clearAttach("a")
        assertNull(ConfigManager.readPendingAttach()["a"])
    }

    @Test
    fun `启动归一化把遗留UPLOADING改成PAUSED`() {
        ConfigManager.markAttachUploading("stale", total = 10, done = 4)
        assertTrue(ConfigManager.readPendingAttach()["stale"]!!.phase == PendingAttach.PHASE_UPLOADING)

        ConfigManager.normalizeStaleAttachPhases()
        val p = ConfigManager.readPendingAttach()["stale"]!!
        assertEquals("进程被杀遗留的 UPLOADING 应归一为 PAUSED", PendingAttach.PHASE_PAUSED, p.phase)
        assertEquals("归一化不丢进度", 4, p.done)
    }

    @Test
    fun `旧JSON缺pendingAttach字段读成空不崩`() {
        // 手写旧结构（扁平，只有 albums/deltaLink，没有 pendingAttach 键）。
        val json = """
            {"albums":{"F1":{"cloudDriveId":"F1","name":"old"}},"deltaLink":"l"}
        """.trimIndent()
        assertFalse("前提：JSON 确实不含 pendingAttach", json.contains("pendingAttach"))
        stateFile().parentFile?.mkdirs()
        stateFile().writeText(json)

        val st = ConfigManager.readMediaSyncState()
        assertTrue("缺字段应读成空 map", st.pendingAttach.isEmpty())
        assertEquals("old", st.albums["F1"]?.name)
    }

    @Test
    fun `uncompleted接入在reconcile跳过判据上可见`() {
        ConfigManager.markAttachUploading("half", total = 30, done = 12)
        // reconcile 用 pendingAttach.keys 判断跳过
        assertTrue("未完成接入的相册名应出现在 pendingAttach keys 中", "half" in ConfigManager.readPendingAttach().keys)
    }

    @Test
    fun `原子写不留临时文件`() {
        ConfigManager.markAttachUploading("a", total = 1, done = 0)
        val tmp = File(stateFile().parentFile, "${stateFile().name}.tmp")
        assertFalse("rename 成功后不应残留 .tmp", tmp.exists())
    }
}
