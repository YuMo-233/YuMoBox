package com.example.yumoflatimagemanager.ui.screens

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「我的相册」三态过滤纯函数单测（纯 JVM，无 Robolectric）。
 * 云相册判定走注入的 isCloud lambda，口径与 AlbumsScreen.badgeFor 的 linked 一致：
 * type == CLOUD || isCloudLinked(album)。
 */
class AlbumCustomFilterTest {

    private fun album(id: String, type: AlbumType, cloudDriveId: String? = null) = Album(
        id = id,
        name = "相册$id",
        coverImage = 0,
        count = 0,
        type = type,
        cloudDriveId = cloudDriveId,
    )

    // 与 badgeFor 的 linked 口径同构：纯云或已接入（cloudDriveId 非空）都算云
    private val isCloud: (Album) -> Boolean = { it.type == AlbumType.CLOUD || it.cloudDriveId != null }

    private val localA = album("a", AlbumType.CUSTOM)
    private val localB = album("b", AlbumType.CUSTOM)
    private val linkedMixed = album("m", AlbumType.CUSTOM, cloudDriveId = "drive-m") // 已接入云的混合相册
    private val cloudOnly = album("c", AlbumType.CLOUD, cloudDriveId = "drive-c")
    private val mixedList = listOf(localA, linkedMixed, cloudOnly, localB)

    // ---- filterCustomAlbums ----

    @Test
    fun all_返回全部且保持原顺序() {
        assertEquals(mixedList, filterCustomAlbums(mixedList, CustomAlbumFilter.ALL, isCloud))
    }

    @Test
    fun local_过滤掉纯云与已接入云的混合相册() {
        val result = filterCustomAlbums(mixedList, CustomAlbumFilter.LOCAL, isCloud)
        assertEquals(listOf("a", "b"), result.map { it.id })
        // 精确断言：纯云与混合相册必须消失，不是留位
        assertTrue(result.none { it.id == "c" || it.id == "m" })
    }

    @Test
    fun cloud_只留纯云与已接入云的混合相册() {
        val result = filterCustomAlbums(mixedList, CustomAlbumFilter.CLOUD, isCloud)
        assertEquals(listOf("m", "c"), result.map { it.id })
    }

    @Test
    fun 空列表各态都不炸且返回空() {
        for (state in CustomAlbumFilter.entries) {
            assertEquals(emptyList<Album>(), filterCustomAlbums(emptyList(), state, isCloud))
        }
    }

    @Test
    fun 全是本地相册时cloud态返回空列表() {
        val locals = listOf(localA, localB)
        assertTrue(filterCustomAlbums(locals, CustomAlbumFilter.CLOUD, isCloud).isEmpty())
    }

    @Test
    fun 全是云相册时local态返回空列表() {
        val clouds = listOf(cloudOnly, linkedMixed)
        assertTrue(filterCustomAlbums(clouds, CustomAlbumFilter.LOCAL, isCloud).isEmpty())
    }

    // ---- nextCustomAlbumFilter：ALL→LOCAL→CLOUD→ALL 循环 ----

    @Test
    fun next循环_all到local到cloud再回all() {
        assertEquals(CustomAlbumFilter.LOCAL, nextCustomAlbumFilter(CustomAlbumFilter.ALL, true))
        assertEquals(CustomAlbumFilter.CLOUD, nextCustomAlbumFilter(CustomAlbumFilter.LOCAL, true))
        assertEquals(CustomAlbumFilter.ALL, nextCustomAlbumFilter(CustomAlbumFilter.CLOUD, true))
    }

    @Test
    fun 无云相册时next恒为all() {
        for (state in CustomAlbumFilter.entries) {
            assertEquals(CustomAlbumFilter.ALL, nextCustomAlbumFilter(state, false))
        }
    }

    // ---- 字符串解析（持久化恢复）----

    @Test
    fun 解析合法值() {
        assertEquals(CustomAlbumFilter.ALL, CustomAlbumFilter.fromPersisted("ALL"))
        assertEquals(CustomAlbumFilter.LOCAL, CustomAlbumFilter.fromPersisted("LOCAL"))
        assertEquals(CustomAlbumFilter.CLOUD, CustomAlbumFilter.fromPersisted("CLOUD"))
    }

    @Test
    fun 解析非法值回落all() {
        assertEquals(CustomAlbumFilter.ALL, CustomAlbumFilter.fromPersisted("garbage"))
        assertEquals(CustomAlbumFilter.ALL, CustomAlbumFilter.fromPersisted(""))
        assertEquals(CustomAlbumFilter.ALL, CustomAlbumFilter.fromPersisted("all")) // 大小写敏感，非精确枚举名即非法
        assertEquals(CustomAlbumFilter.ALL, CustomAlbumFilter.fromPersisted("local")) // 小写枚举名非法，必须回落 ALL（否则 uppercase 变异会误判为合法）
        assertEquals(CustomAlbumFilter.ALL, CustomAlbumFilter.fromPersisted("cloud"))
        assertEquals(CustomAlbumFilter.ALL, CustomAlbumFilter.fromPersisted("CLOUD "))
        assertEquals(CustomAlbumFilter.ALL, CustomAlbumFilter.fromPersisted("LOCAL;DROP"))
    }

    @Test
    fun toPersisted与fromPersisted往返一致() {
        for (state in CustomAlbumFilter.entries) {
            assertEquals(state, CustomAlbumFilter.fromPersisted(state.toPersisted()))
        }
    }
}
