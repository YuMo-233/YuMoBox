package com.example.yumoflatimagemanager.feature.secure.manager

import android.content.Context
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 一次只修改选中的相册身份。确认和错误恢复统一由安全模式处理。 */
class AlbumPrivacyManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val selectionManager: SelectionManager,
    private val mediaContentManager: MediaContentManager,
    private val onLoadAlbumData: () -> Unit
) {
    private var activeToggleJob: Job? = null

    fun toggleSelectedAlbumsPrivacy() {
        val albums = selectionManager.selectedAlbums.filter {
            it.type != AlbumType.MAIN && it.type != AlbumType.SYSTEM
        }
        if (albums.isEmpty()) {
            AppMessageBus.show("请选择可设置私密的相册")
            return
        }
        if (activeToggleJob?.isActive == true) {
            AppMessageBus.show("正在保存上一批相册的私密设置")
            return
        }
        val ids = albums.map { it.id }.distinct()
        val hide = !ids.all { SecureModeManager.isAlbumPrivate(context, it) }
        val owner = SecureModeManager.beginPrivacyOverrideBatch()
        AppMessageBus.showIndeterminate(if (hide) "正在设置私密相册…" else "正在恢复相册…")
        activeToggleJob = scope.launch {
            var done = 0
            try {
                SecureModeManager.markPrivacyPending(ids, hide, owner)
                mediaContentManager.suspendReload = true
                withContext(Dispatchers.Main) { onLoadAlbumData() }
                for ((index, id) in ids.withIndex()) {
                    if (withContext(NonCancellable) { SecureModeManager.setAlbumPrivate(context, id, hide) }) done++
                    AppMessageBus.showProgress("正在处理相册 ${index + 1}/${ids.size}", (index + 1f) / ids.size)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                SecureModeManager.clearPrivacyPending(ids, owner)
                mediaContentManager.suspendReload = false
                withContext(NonCancellable + Dispatchers.Main) {
                    if (done == ids.size) {
                        selectionManager.clearSelection()
                        selectionManager.toggleSelectionMode()
                        AppMessageBus.show(if (hide) "已设置 $done 本私密相册，仅保护本层照片和视频"
                            else "已取消 $done 本相册的私密设置，系统图库更新中")
                    } else {
                        AppMessageBus.show("已完成 $done 本，另有 ${ids.size - done} 本待处理", kind = AppMessageBus.NoticeKind.ERROR)
                    }
                    mediaContentManager.forceRefresh()
                }
            }
        }
    }
}
