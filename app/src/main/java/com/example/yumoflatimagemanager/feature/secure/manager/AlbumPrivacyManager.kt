package com.example.yumoflatimagemanager.feature.secure.manager

import android.content.Context
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.ui.SelectionManager
import com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 相册隐私切换（设为私密 / 取消私密）。
 *
 * 领域前提：**私密 = 文件夹名加 `.` 前缀 + 登记进私密清单**，两者必须同步——
 * 只加前缀不登记，安全模式下相册会凭空消失；只登记不加前缀，文件仍对其它应用可见。
 *
 * 四条路径（原 224 行单体函数的四段）：
 * 1. [collectTargets] 过滤系统/主要相册（它们不可私密）并判定整批方向；
 * 2. [revertToPublic] 取消私密；
 * 3. [moveToPrivate] 设为私密（无子文件夹的立即改，带子文件夹的收集待确认）；
 * 4. [requestSubfolderConfirm] + [finishAndRefresh] 确认与收尾。
 *
 * 见 ADR 0022 ⑤5。**行为变更记录**：原实现在"设为私密且无子文件夹"路径上会收尾两次
 * （两次 loadAllMedia + 两次 Toast），迁移时收敛为一次。
 */
class AlbumPrivacyManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val selectionManager: SelectionManager,
    private val mediaContentManager: MediaContentManager,
    private val findAlbumRealPath: (String) -> String?,
    private val onRequestSubfolderConfirm: (List<AlbumSubFoldersInfo>, onConfirm: () -> Unit, onCancel: () -> Unit) -> Unit,
    private val onLoadAlbumData: () -> Unit
) {

    /** 批量计数（跨步骤累加，替代原实现的顶层 var 捕获） */
    private class Tally {
        var success = 0
        var failure = 0
    }

    private class Targets(val albums: List<Album>, val allPrivate: Boolean)

    /** 同一时刻只允许一个切换任务：后点覆盖前点（取消上一个），避免两次操作在同一批文件夹上互踩 */
    private var activeToggleJob: Job? = null

    /**
     * 切换选中相册的私密状态。
     *
     * 交互口径（Item 356-A）：**点下去立刻生效**——先把切换后的状态在内存里置好并马上刷新相册列表，
     * 真正的文件操作放后台继续；后台结束后做一次一致性校准（撤掉乐观状态、按磁盘配置重刷），
     * 失败的相册由 showToggleResult 报出并随校准回滚（不静默失败）。
     *
     * 单飞：后点覆盖前点——新点击先取消上一个任务。文件改动段包在 [NonCancellable] 里，
     * 因此被取消也不会停在「改了名却没登记」的半截状态；乐观状态按批次 owner 撤销，
     * 旧批次收尾不会抹掉新批次刚盖上的状态。
     */
    fun toggleSelectedAlbumsPrivacy() {
        val owner = SecureModeManager.beginPrivacyOverrideBatch()
        activeToggleJob?.cancel()
        activeToggleJob = scope.launch {
            val targets = collectTargets() ?: return@launch
            val secureModeEnabled = SecureModeManager.isSecureModeEnabled(context)
            val keys = targets.albums.map { privateKeyOf(it) }
            val goingPrivate = !targets.allPrivate
            /** 收尾是否已做过（[finishAndRefresh] 已经重刷过一次就不再重刷） */
            var settled = false
            /** 需等用户在子文件夹确认框里点确定/取消 → 乐观状态延到回调结束时再撤 */
            var deferredClear = false

            try {
                // ① 点下去立刻生效：先置乐观状态并马上刷新相册列表（不动磁盘配置）
                SecureModeManager.markPrivacyPending(keys, goingPrivate, owner)
                withContext(Dispatchers.Main) { onLoadAlbumData() }

                // ── 挂起 Observer，避免批量改名触发大量重载 ──
                mediaContentManager.suspendReload = true

                val tally = Tally()
                if (targets.allPrivate) {
                    // 文件改动段不可取消：协程被取消也不许把某个相册改到一半
                    withContext(Dispatchers.IO + NonCancellable) {
                        revertToPublic(targets.albums, secureModeEnabled, tally)
                    }
                    finishAndRefresh(true, tally)
                    settled = true
                } else {
                    val pendingConfirm = withContext(Dispatchers.IO + NonCancellable) {
                        moveToPrivate(targets.albums, secureModeEnabled, tally)
                    }
                    if (pendingConfirm.isEmpty()) {
                        finishAndRefresh(false, tally)
                        settled = true
                    } else {
                        deferredClear = true
                        requestSubfolderConfirm(pendingConfirm, secureModeEnabled, tally, keys, owner)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(NonCancellable + Dispatchers.Main) {
                    AppMessageBus.show("设置失败：${e.message ?: "未知错误"}")
                }
            } finally {
                // ② 一致性校准：撤掉本批乐观状态，状态回到磁盘配置；失败/被取消也要走到这里（不静默）
                if (!deferredClear) {
                    withContext(NonCancellable) {
                        SecureModeManager.clearPrivacyPending(keys, owner)
                        mediaContentManager.suspendReload = false
                        // 没走到 finishAndRefresh 就已经重刷过：再补一次，让界面回到磁盘上的真实状态
                        if (!settled) {
                            withContext(Dispatchers.Main) { runCatching { onLoadAlbumData() } }
                        }
                    }
                }
            }
        }
    }

    /** 步骤 1：过滤掉系统相册和主要相册，只处理自定义相册；并判定整批方向 */
    private fun collectTargets(): Targets? {
        val selectedAlbums = selectionManager.selectedAlbums
        val nonSystemAlbums = selectedAlbums.filter {
            it.type != AlbumType.MAIN && it.type != AlbumType.SYSTEM
        }
        if (nonSystemAlbums.isEmpty()) return null

        val allPrivate = nonSystemAlbums.all { album ->
            SecureModeManager.isAlbumPrivate(context, privateKeyOf(album))
        }
        return Targets(nonSystemAlbums, allPrivate)
    }

    /**
     * 私密清单里登记用的键 = **裸相册名**。本地/私密相册的 `id` 本就是裸名；纯云相册的 `id`
     * 是 `cloud_<driveId>`，必须去掉前缀，否则私密判定（`isAlbumPrivate(裸名)`）永远落空、
     * 下载落点也判不出私密（真机复现：纯云相册设私密后下载仍落公开目录）。
     */
    private fun privateKeyOf(album: Album): String =
        if (album.id.startsWith("cloud_")) album.name else album.id

    /**
     * 步骤 2：取消私密。
     *
     * 宽容策略（与设置相反）：文件夹已删 / 路径找不到 / 公开失败，都**仍然清理私密清单**，
     * 否则相册会永远卡在"配置说它私密、磁盘上却没有它"的状态。
     */
    private suspend fun revertToPublic(
        albums: List<Album>,
        secureModeEnabled: Boolean,
        tally: Tally
    ) {
        // 智能查找路径（同时尝试 albumId 和 .albumId，以及文件系统）
        albums.forEach { album ->
            val albumPath = smartFindAlbumPath(privateKeyOf(album))

            if (albumPath != null) {
                val folderExists = File(albumPath).exists()

                if (!folderExists) {
                    // 文件夹已被删除 → 仅从配置移除，不报错
                    SecureModeManager.removePrivateAlbum(context, privateKeyOf(album))
                    tally.success++
                    ando.file.core.FileLogger.i("Album folder deleted, removed from private list: ${album.id}")
                    return@forEach
                }

                // 文件夹存在 → 执行公开操作
                var operationSuccess = true
                if (secureModeEnabled) {
                    operationSuccess = SecureModeManager.makeAlbumPublic(context, albumPath)
                }

                if (operationSuccess) {
                    SecureModeManager.removePrivateAlbum(context, privateKeyOf(album))
                    tally.success++
                } else {
                    // 公开失败（如重命名冲突等）→ 仍然清理配置，避免卡死
                    ando.file.core.FileLogger.w("makeAlbumPublic failed for $albumPath, still removing from private list")
                    SecureModeManager.removePrivateAlbum(context, privateKeyOf(album))
                    tally.success++
                }
            } else {
                // 路径完全找不到 → 仅从配置移除，不报错
                SecureModeManager.removePrivateAlbum(context, privateKeyOf(album))
                tally.success++
                ando.file.core.FileLogger.i("Album path not found, removed from private list: ${album.id}")
            }
        }
    }

    /**
     * 步骤 3：设为私密。
     *
     * @return 含媒体且有子文件夹、需要用户确认的相册（确认后才会真正改名）
     */
    private suspend fun moveToPrivate(
        albums: List<Album>,
        secureModeEnabled: Boolean,
        tally: Tally
    ): List<Pair<Album, String>> {
        val albumsWithSubfolders = mutableListOf<Pair<Album, String>>()
        val albumsWithoutSubfolders = mutableListOf<Pair<Album, String>>()

        albums.forEach { album ->
            val allAlbumPaths = AlbumPathManager.getAllAlbumRealPaths(context, privateKeyOf(album))

            if (allAlbumPaths.isEmpty()) {
                // 找不到路径 → 可能是空文件夹或被删 → 仅记录到配置，跳过文件操作
                SecureModeManager.addPrivateAlbum(context, privateKeyOf(album))
                tally.success++
                ando.file.core.FileLogger.i("No media paths for album ${album.id}, added to private list directly")
            } else {
                var albumHadMedia = false
                allAlbumPaths.forEach { albumPath ->
                    if (SecureModeManager.containsMediaFiles(albumPath)) {
                        albumHadMedia = true
                        if (SecureModeManager.containsSubFolders(albumPath)) {
                            albumsWithSubfolders.add(Pair(album, albumPath))
                        } else {
                            albumsWithoutSubfolders.add(Pair(album, albumPath))
                        }
                    }
                }
                // 路径存在但没有媒体文件 → 直接加配置
                if (!albumHadMedia) {
                    SecureModeManager.addPrivateAlbum(context, privateKeyOf(album))
                    tally.success++
                    ando.file.core.FileLogger.i("Album ${album.id} has no media files, added to private list directly")
                }
            }
        }

        // 处理无子文件夹的相册（直接改，不需要确认）
        albumsWithoutSubfolders.forEach { (album, albumPath) ->
            var operationSuccess = true
            if (secureModeEnabled) {
                operationSuccess = SecureModeManager.makeAlbumPrivate(context, albumPath)
            }

            if (operationSuccess) {
                SecureModeManager.addPrivateAlbum(context, privateKeyOf(album))
                tally.success++
            } else {
                tally.failure++
            }
        }

        return albumsWithSubfolders
    }

    /** 步骤 4a：有子文件夹的相册需要用户确认后才改名 */
    private suspend fun requestSubfolderConfirm(
        pending: List<Pair<Album, String>>,
        secureModeEnabled: Boolean,
        tally: Tally,
        keys: List<String>,
        owner: Long
    ) {
        val albumsInfo = pending.map { (album, albumPath) ->
            val subFolders = SecureModeManager.getSubFolders(albumPath)
            AlbumSubFoldersInfo(albumName = album.name, subFolders = subFolders)
        }

        withContext(Dispatchers.Main) {
            onRequestSubfolderConfirm(
                albumsInfo,
                {
                    scope.launch(Dispatchers.IO) {
                        try {
                            var innerSuccessCount = 0
                            var innerFailureCount = 0

                            pending.forEach { (album, albumPath) ->
                                var operationSuccess = true
                                if (secureModeEnabled) {
                                    operationSuccess = SecureModeManager.makeAlbumPrivate(context, albumPath)
                                }

                                if (operationSuccess) {
                                    SecureModeManager.addPrivateAlbum(context, privateKeyOf(album))
                                    innerSuccessCount++
                                } else {
                                    innerFailureCount++
                                }
                            }

                            tally.success += innerSuccessCount
                            tally.failure += innerFailureCount
                            finishAndRefresh(false, tally)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ando.file.core.FileLogger.e("Error making albums private: ${e.message}")
                            withContext(NonCancellable + Dispatchers.Main) {
                                AppMessageBus.show("操作失败：${e.message ?: "未知错误"}")
                            }
                        } finally {
                            // 确认流程结束（成功/失败）：撤本批乐观状态，之后一律以磁盘配置为准
                            withContext(NonCancellable) {
                                SecureModeManager.clearPrivacyPending(keys, owner)
                                mediaContentManager.suspendReload = false
                            }
                        }
                    }
                },
                {
                    // 用户取消：撤掉乐观状态并从磁盘重刷，相册回到真实状态（不静默）
                    scope.launch(Dispatchers.Main) {
                        SecureModeManager.clearPrivacyPending(keys, owner)
                        mediaContentManager.suspendReload = false
                        runCatching { onLoadAlbumData() }
                    }
                }
            )
        }
    }
    /** 步骤 4b：恢复媒体重载、刷新相册数据、退出选择模式、提示结果（全流程只走一次） */
    private suspend fun finishAndRefresh(allPrivate: Boolean, tally: Tally) {
        withContext(Dispatchers.IO) {
            mediaContentManager.loadAllMedia()
        }
        withContext(Dispatchers.Main) {
            mediaContentManager.suspendReload = false
            onLoadAlbumData()
            selectionManager.clearSelection()
            selectionManager.toggleSelectionMode()
            showToggleResult(allPrivate, tally.success, tally.failure)
        }
    }

    /** 智能查找相册路径，支持公/私两种文件夹名：优先查 MediaStore，再直接查文件系统 */
    private fun smartFindAlbumPath(albumId: String): String? {
        // 1. 用原始 ID 查
        findAlbumRealPath(albumId)?.let { return it }
        // 2. 用 . 前缀查（私密文件夹名）
        findAlbumRealPath(".$albumId")?.let { return it }
        // 3. 直接按文件系统查
        val baseStorage = StoragePathCompat.getExternalStorageDirectory(context).absolutePath
        listOf(albumId, ".$albumId").forEach { name ->
            val file = File("$baseStorage/$name")
            if (file.exists() && file.isDirectory) return file.absolutePath
        }
        return null
    }

    private fun showToggleResult(allPrivate: Boolean, successCount: Int, failureCount: Int) {
        if (failureCount > 0) {
            AppMessageBus.show("操作部分失败：成功${successCount}个，失败${failureCount}个")
        } else if (successCount > 0) {
            val message = if (allPrivate) {
                "成功公开${successCount}个相册"
            } else {
                "成功设置${successCount}个相册为私密"
            }
            AppMessageBus.show(message)
        }
    }
}
