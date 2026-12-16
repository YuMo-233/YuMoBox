package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerTrimPolicyTest {

    @Test
    fun `无内存压力不回收`() {
        assertEquals(0, ViewerTrimPolicy.releaseLevelFor(0))
    }

    @Test
    fun `RUNNING_MODERATE 只丢瓦片`() {
        assertEquals(ViewerTrimPolicy.LEVEL_RELEASE_TILES, ViewerTrimPolicy.releaseLevelFor(5))
    }

    @Test
    fun `RUNNING_LOW 只丢瓦片`() {
        assertEquals(ViewerTrimPolicy.LEVEL_RELEASE_TILES, ViewerTrimPolicy.releaseLevelFor(10))
    }

    @Test
    fun `UI_HIDDEN 连内存缓存一起丢`() {
        // 界面已不可见：图片库内存缓存留着没有即时收益，全交
        assertEquals(ViewerTrimPolicy.LEVEL_RELEASE_ALL, ViewerTrimPolicy.releaseLevelFor(20))
    }

    @Test
    fun `BACKGROUND 连内存缓存一起丢`() {
        assertEquals(ViewerTrimPolicy.LEVEL_RELEASE_ALL, ViewerTrimPolicy.releaseLevelFor(40))
    }

    @Test
    fun `MODERATE 连内存缓存一起丢`() {
        assertEquals(ViewerTrimPolicy.LEVEL_RELEASE_ALL, ViewerTrimPolicy.releaseLevelFor(60))
    }

    @Test
    fun `RUNNING_CRITICAL 连内存缓存一起丢`() {
        assertEquals(ViewerTrimPolicy.LEVEL_RELEASE_ALL, ViewerTrimPolicy.releaseLevelFor(15))
    }

    @Test
    fun `COMPLETE 连内存缓存一起丢`() {
        assertEquals(ViewerTrimPolicy.LEVEL_RELEASE_ALL, ViewerTrimPolicy.releaseLevelFor(80))
    }

    @Test
    fun `未知高等级也保守当重度压力`() {
        // 系统未来新增等级：高于临界值一律按最严处理，宁多丢不少丢
        assertEquals(ViewerTrimPolicy.LEVEL_RELEASE_ALL, ViewerTrimPolicy.releaseLevelFor(999))
    }

    @Test
    fun `负等级不回收`() {
        assertEquals(0, ViewerTrimPolicy.releaseLevelFor(-1))
    }
}
