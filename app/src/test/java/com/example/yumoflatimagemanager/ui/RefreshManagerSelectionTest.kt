package com.example.yumoflatimagemanager.ui

import android.net.Uri
import com.example.yumoflatimagemanager.data.ImageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 离开相册清选中（角标残留兜底）。
 *
 * 关键回归点：旧实现 `refreshSelectionMode` 只在 isSelectionMode==true 时才 toggle，
 * 若 selectedImages 残留而多选态已是 false（拖选退出漏清等），勾选集合永远擦不掉——
 * 图片网格的勾只看 isSelected，于是"退出相册再进来角标还在"。现改为无条件清空。
 *
 * 走 Robolectric 仅为让 `Uri.parse` 有实现（逻辑本身是纯状态操作）。
 */
@RunWith(RobolectricTestRunner::class)
class RefreshManagerSelectionTest {

    private fun image(id: String) = ImageItem(
        id = id,
        uri = Uri.parse("content://media/external/images/media/$id"),
        albumId = "demo",
        name = "$id.jpg"
    )

    @Test
    fun 多选态下离开相册清空选中并退出多选() {
        val sel = SelectionManagerImpl()
        sel.toggleSelectionMode()
        sel.selectImage(image("a"))
        val rm = createRefreshManager(sel, ScreenManagerImpl())

        rm.refreshSelectionMode()

        assertFalse(sel.isSelectionMode)
        assertTrue(sel.selectedImages.isEmpty())
    }

    @Test
    fun 选中残留但多选态已关闭时仍被清空_核心回归() {
        val sel = SelectionManagerImpl()
        // 模拟"拖选退出"漏清：选中集合有值，但多选态是 false
        sel.selectedImages = listOf(image("a"), image("b"))
        sel.isSelectionMode = false
        val rm = createRefreshManager(sel, ScreenManagerImpl())

        rm.refreshSelectionMode()

        assertTrue("残留选中必须被清空", sel.selectedImages.isEmpty())
        assertFalse(sel.isSelectionMode)
    }

    @Test
    fun 无选中无多选时幂等不报错() {
        val sel = SelectionManagerImpl()
        val rm = createRefreshManager(sel, ScreenManagerImpl())
        rm.refreshSelectionMode()
        assertEquals(0, sel.selectedImages.size)
        assertFalse(sel.isSelectionMode)
    }
}
