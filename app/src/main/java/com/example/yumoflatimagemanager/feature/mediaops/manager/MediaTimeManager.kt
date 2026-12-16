package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.content.Context
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.example.yumoflatimagemanager.utils.CloudGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 选中图片的时间属性更新（拍摄时间 / 修改时间）。
 *
 * 两条不变量：
 * 1. **顺序决定结果**：批量"设为当前时间"时按网格顺序每秒递减，否则全部同秒会让
 *    "按修改时间排序"失去原有的先后关系；
 * 2. **先 EXIF 后 mtime**：两次重扫后 MediaStore 的 `DATE_TAKEN` 与 `DATE_MODIFIED`
 *    都来自同一份文件状态，先改 mtime 会把拍摄时间带偏。
 *
 * 见 ADR 0022 ⑤6。
 */
class MediaTimeManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val selectionManager: SelectionManager,
    private val onRefreshMedia: () -> Unit
) {

    /** 对选中图片批量更新拍摄时间 */
    fun updateSelectedTakenTime(takenTimeMillis: Long) {
        // 云图无本地文件，写 EXIF/mtime 会静默失败：先剔除。
        val targets = CloudGuard.localOnly(context, selectionManager.selectedImages, "修改拍摄时间")
        if (targets.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            targets.forEach { item ->
                TimeMetadataUpdater.updateTakenTimeWithExif(context, item.uri, takenTimeMillis)
            }
        }
    }

    /**
     * 将选中图片的修改时间与拍摄时间批量设为当前时间；按传入顺序（当前网格从上到下）每秒递减，
     * 使结果在按修改时间/拍摄时间排序时仍保持原有先后顺序。
     */
    fun updateSelectedModifyTimeToNow(orderedTargetsRaw: List<ImageItem>) {
        // 云图无本地文件：先剔除（顺序保留，因每秒递减依赖网格顺序）。
        val orderedTargets = CloudGuard.localOnly(context, orderedTargetsRaw, "修改时间")
        if (orderedTargets.isEmpty()) return
        val nowSeconds = System.currentTimeMillis() / 1000
        scope.launch(Dispatchers.IO) {
            var modifyOk = 0
            var takenOk = 0
            orderedTargets.forEachIndexed { index, item ->
                val targetMillis = (nowSeconds - index) * 1000L
                // 先写拍摄时间（EXIF），再落修改时间（文件 mtime）；两次重扫后 MediaStore 的
                // DATE_TAKEN 与 DATE_MODIFIED 都来自同一份文件状态，避免先改 mtime 使拍摄时间被带偏
                if (TimeMetadataUpdater.updateTakenTimeWithExif(context, item.uri, targetMillis)) {
                    takenOk++
                }
                if (TimeMetadataUpdater.updateModifyTime(context, item.uri, targetMillis)) {
                    modifyOk++
                }
            }
            val failed = orderedTargets.size - modifyOk
            val msg = when {
                failed == 0 && takenOk == orderedTargets.size ->
                    "已将 ${orderedTargets.size} 张图片的修改时间与拍摄时间更新为当前时间"
                failed == 0 ->
                    "修改时间已全部更新，拍摄时间成功 $takenOk 张（其余可能为不支持格式）"
                else -> "更新成功 $modifyOk 张，失败 $failed 张"
            }
            withContext(Dispatchers.Main) {
                AppMessageBus.show(msg)
                // 时间戳变化后重新读取媒体并应用当前排序，等价于手动"刷新"，否则列表顺序不会更新
                if (modifyOk > 0) onRefreshMedia()
            }
        }
    }
}
