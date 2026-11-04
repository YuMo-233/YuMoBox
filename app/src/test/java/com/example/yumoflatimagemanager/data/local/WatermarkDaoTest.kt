package com.example.yumoflatimagemanager.data.local

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.example.yumoflatimagemanager.data.WatermarkAnchor
import com.example.yumoflatimagemanager.data.WatermarkPreset
import com.example.yumoflatimagemanager.data.WatermarkType
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * WatermarkDao 行为测试（ADR 0029）。
 *
 * 水印预设主存储在 JSON 文件（ADR 0012），Room 表是运行缓存；这里验证缓存表的
 * 增删改查与「整体替换」语义（replaceAllPresets 必须先清后插，否则旧预设会残留）。
 */
@RunWith(RobolectricTestRunner::class)
class WatermarkDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: WatermarkDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.watermarkDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun preset(name: String, isDefault: Boolean = false, createdAt: Long = 0L) =
        WatermarkPreset(
            name = name,
            type = WatermarkType.TEXT,
            text = "水印",
            isDefault = isDefault,
            createdAt = createdAt
        )

    @Test
    fun `插入返回主键且字段往返一致`() = runTest {
        val id = dao.insertPreset(preset("预设A"))
        val loaded = dao.getPresetById(id)!!
        assertThat(loaded.name).isEqualTo("预设A")
        assertThat(loaded.type).isEqualTo(WatermarkType.TEXT)
        assertThat(loaded.text).isEqualTo("水印")
    }

    @Test
    fun `百分比字段往返保留`() = runTest {
        val p = preset("P").copy(textSizePct = 3.25f, offsetXPct = 1.5f, offsetYPct = 2.5f)
        val id = dao.insertPreset(p)
        val loaded = dao.getPresetById(id)!!
        assertThat(loaded.textSizePct).isWithin(0.0001f).of(3.25f)
        assertThat(loaded.offsetXPct).isWithin(0.0001f).of(1.5f)
        assertThat(loaded.offsetYPct).isWithin(0.0001f).of(2.5f)
    }

    @Test
    fun `默认预设排在前面`() = runTest {
        dao.insertPreset(preset("普通", isDefault = false, createdAt = 100))
        dao.insertPreset(preset("默认", isDefault = true, createdAt = 50))
        val list = dao.getAllPresetsOnce()
        assertThat(list.map { it.name }).containsExactly("默认", "普通").inOrder()
    }

    @Test
    fun `删除后预设数减少`() = runTest {
        val id = dao.insertPreset(preset("待删"))
        assertThat(dao.getPresetsCount()).isEqualTo(1)
        dao.deletePresetById(id)
        assertThat(dao.getPresetsCount()).isEqualTo(0)
    }

    @Test
    fun `replaceAllPresets 整体替换不残留旧项`() = runTest {
        dao.insertPreset(preset("旧1"))
        dao.insertPreset(preset("旧2"))
        dao.replaceAllPresets(listOf(preset("新1"), preset("新2")))
        assertThat(dao.getAllPresetsOnce().map { it.name }).containsExactly("新1", "新2")
    }

    @Test
    fun `update 修改已有预设`() = runTest {
        val id = dao.insertPreset(preset("原名"))
        dao.updatePreset(dao.getPresetById(id)!!.copy(name = "改名"))
        assertThat(dao.getPresetById(id)?.name).isEqualTo("改名")
    }

    @Test
    fun `getAllPresets 的 Flow 在插入后重新发射`() = runTest {
        dao.getAllPresets().test {
            assertThat(awaitItem()).isEmpty()
            dao.insertPreset(preset("新预设"))
            assertThat(awaitItem().map { it.name }).containsExactly("新预设")
            cancelAndIgnoreRemainingEvents()
        }
    }
}
