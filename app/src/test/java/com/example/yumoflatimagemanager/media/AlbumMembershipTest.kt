package com.example.yumoflatimagemanager.media

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 移动后相册归属判定的行为锁定。
 *
 * 为什么值得测：判错一律会让图片在移动后要么凭空消失、要么错误地留在已不属于它的相册，
 * 两种都是静默错误（没有异常、没有日志），只能靠手测发现。
 */
class AlbumMembershipTest {

    private fun album(id: String, type: AlbumType = AlbumType.CUSTOM) = Album(
        id = id,
        name = id,
        coverImage = 0,
        coverUri = null,
        count = 0,
        type = type
    )

    // ==================== 聚合相册 ====================

    @Test
    fun `所有相册移动后仍包含图片`() {
        assertTrue(AlbumMembership.staysInAlbum(album("all", AlbumType.MAIN), "任意来源", "目标相册", emptyList()))
    }

    @Test
    fun `视频相册移动后仍包含图片`() {
        assertTrue(AlbumMembership.staysInAlbum(album("video", AlbumType.MAIN), "任意来源", "目标相册", emptyList()))
    }

    // ==================== 分类相册 ====================

    @Test
    fun `分类相册移动到子相册后仍包含`() {
        assertTrue(
            AlbumMembership.staysInAlbum(
                album("grouped", AlbumType.GROUPED),
                "来源", "子相册A", listOf("子相册A", "子相册B")
            )
        )
    }

    @Test
    fun `分类相册移动到非子相册后离开`() {
        assertFalse(
            AlbumMembership.staysInAlbum(
                album("grouped", AlbumType.GROUPED),
                "来源", "外部相册", listOf("子相册A", "子相册B")
            )
        )
    }

    // ==================== 标签虚拟相册 ====================

    @Test
    fun `标签相册移动后必然离开`() {
        // 标签相册按图片地址匹配，移动换地址
        assertFalse(
            AlbumMembership.staysInAlbum(
                album("tag_42"), "来源", "来源", emptyList()
            )
        )
    }

    // ==================== 截图 / 录屏 ====================

    @Test
    fun `截图相册移动到截图目录后仍包含`() {
        assertTrue(
            AlbumMembership.staysInAlbum(
                album("screenshots", AlbumType.MAIN), "来源", "Screenshots", emptyList()
            )
        )
    }

    @Test
    fun `截图相册移动到相机目录后离开`() {
        assertFalse(
            AlbumMembership.staysInAlbum(
                album("screenshots", AlbumType.MAIN), "来源", "Camera", emptyList()
            )
        )
    }

    @Test
    fun `录屏相册移动到录屏目录后仍包含`() {
        assertTrue(
            AlbumMembership.staysInAlbum(
                album("screen_recordings", AlbumType.MAIN), "来源", "ScreenRecordings", emptyList()
            )
        )
    }

    // ==================== 普通相册 ====================

    @Test
    fun `移动到自身目录后仍包含`() {
        assertTrue(
            AlbumMembership.staysInAlbum(album("我的相册"), "我的相册", "我的相册", emptyList())
        )
    }

    @Test
    fun `移动到其他目录后离开`() {
        assertFalse(
            AlbumMembership.staysInAlbum(album("我的相册"), "我的相册", "别的相册", emptyList())
        )
    }

    // ==================== 目录名归一 ====================
    @Test
    fun `私密目录名去掉点前缀`() {
        assertEquals("我的相册", AlbumMembership.folderNameOf("/storage/emulated/0/Pictures/.我的相册"))
    }

    @Test
    fun `普通目录名保持原样`() {
        assertEquals("我的相册", AlbumMembership.folderNameOf("/storage/emulated/0/Pictures/我的相册"))
    }

    // ==================== targetFolderNameOf（乐观更新免查询算目标目录名） ====================
    // 必须与 folderNameOf(getAlbumPhysicalPath(albumName)) 恒等，否则转圈/移除会判错。

    @Test
    fun `系统相册名映射到真实目录名`() {
        assertEquals("Camera", AlbumMembership.targetFolderNameOf("相机"))
        assertEquals("Screenshots", AlbumMembership.targetFolderNameOf("截图"))
        assertEquals("Camera", AlbumMembership.targetFolderNameOf("视频"))
    }

    @Test
    fun `普通相册名就是目录名`() {
        assertEquals("我的相册", AlbumMembership.targetFolderNameOf("我的相册"))
    }

    @Test
    fun `私密相册名去掉点前缀`() {
        assertEquals("我的相册", AlbumMembership.targetFolderNameOf(".我的相册"))
    }

    // ==================== belongsTo（补回移动中条目的归属确认） ====================

    @Test
    fun `所有相册认领任意来源的移动中条目`() {
        assertTrue(AlbumMembership.belongsTo(album("all", AlbumType.MAIN), "来源", emptyList()))
    }

    @Test
    fun `分类相册只认领子相册的移动中条目`() {
        val grouped = album("grouped", AlbumType.GROUPED)
        assertTrue(AlbumMembership.belongsTo(grouped, "子相册A", listOf("子相册A")))
        assertFalse(AlbumMembership.belongsTo(grouped, "外部相册", listOf("子相册A")))
    }

    @Test
    fun `普通相册只认领同目录的移动中条目`() {
        assertTrue(AlbumMembership.belongsTo(album("我的相册"), "我的相册", emptyList()))
        assertFalse(AlbumMembership.belongsTo(album("我的相册"), "别的相册", emptyList()))
    }
}
