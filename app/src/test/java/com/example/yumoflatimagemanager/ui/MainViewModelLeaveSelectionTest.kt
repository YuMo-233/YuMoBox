package com.example.yumoflatimagemanager

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 退后台清瞬时视图状态：不得清多选。
 *
 * 用户场景：相册网格长按进入多选 → 点开大图（独立 PhotoViewerActivity）→ 用系统返回键退出大图。
 * 打开大图会让 MainActivity 走 onStop，旧实现 `clearTransientViewStateForLeave` 里调
 * `selectionManager.exitSelectionMode()`，于是回来时多选与勾选全丢（本任务要修的 bug）。
 * 用户进一步要求"退后台（Home/切应用）再回来也保留多选"，即彻底不在生命周期回调里清多选。
 *
 * 走真实入口 [MainViewModel.onImageLongClick] 复现"长按进入多选并勾选"，
 * 再直接调 `clearTransientViewStateForLeave()`（= MainActivity.onStop 调的同一方法）。
 *
 * Robolectric 用于让 Uri/文件系统/ConfigManager 有运行环境；
 * TempExternalStorageRule 隔离 StoragePathCompat 的外部存储目录，
 * SingletonResetRule 清 AppDatabase 等进程级单例。断言本身是纯状态检查。
 */
@RunWith(RobolectricTestRunner::class)
class MainViewModelLeaveSelectionTest {

    @get:Rule
    val singletons = SingletonResetRule()

    @get:Rule
    val storage = TempExternalStorageRule()

    private fun image(id: String) = ImageItem(
        id = id,
        uri = Uri.parse("content://media/external/images/media/$id"),
        albumId = "demo",
        name = "$id.jpg"
    )

    @Test
    fun 退后台清空瞬时状态后多选与勾选仍保留_核心回归() {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext(), false)

        // 真实入口：长按图一进入多选并勾选（锚点），再点图二勾选（多选态下长按不切换勾选，
        // 只有单击才切换——与真实操作序列一致）
        vm.onImageLongClick(image("a"))
        vm.onImageClick(image("b"))

        assertTrue("进入长按后应处于多选态", vm.isSelectionMode)
        assertEquals(2, vm.selectedImages.size)

        // MainActivity.onStop 走的同一入口
        vm.clearTransientViewStateForLeave()

        // 多选与勾选必须原样保留
        assertTrue("退后台后多选态不应被清", vm.isSelectionMode)
        assertEquals("退后台后勾选集合应原样保留", 2, vm.selectedImages.size)
        assertTrue(
            "勾选集合应包含之前那两张",
            vm.selectedImages.map { it.id }.containsAll(setOf("a", "b"))
        )
    }

    @Test
    fun 退后台仍清已移动角标_清理未被一并删空() {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext(), false)

        // 制造"已移动"角标（经 MediaActions 委托转发到 MainViewModel 的 _movedImageNames）
        vm.addMovedImageName("moved.jpg")
        assertTrue("移动角标应已写入", vm.movedImageNames.contains("moved.jpg"))

        // 同时进入多选并勾选，确保删掉的是 moved 那行、不是整个函数体
        vm.onImageLongClick(image("a"))
        vm.clearTransientViewStateForLeave()

        // moved 角标被清
        assertTrue("退后台后已移动角标应被清", vm.movedImageNames.isEmpty())
        // 但多选与勾选不受影响
        assertTrue("退后台后多选态不应被清", vm.isSelectionMode)
        assertEquals("退后台后勾选集合应保留", 1, vm.selectedImages.size)
    }

    @Test
    fun 无多选无移动时调用幂等() {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext(), false)
        vm.clearTransientViewStateForLeave()
        assertTrue(vm.movedImageNames.isEmpty())
        // 未进过多选，调用不应意外把多选态打开
        assertTrue(!vm.isSelectionMode)
    }
}
