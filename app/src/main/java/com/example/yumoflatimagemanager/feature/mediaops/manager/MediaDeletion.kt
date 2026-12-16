package com.example.yumoflatimagemanager.feature.mediaops.manager

import com.example.yumoflatimagemanager.data.ImageItem

/**
 * 删除的**顺序不变量**：先给待删图片建档（标签归档），再删文件，删完才刷新。
 *
 * 归档必须早于删文件——建档要读像素算内容哈希，文件一删就读不到了（见 CONTEXT
 * 「删除档案」「复活窗口」）。此前删图片（DeleteOperations）与删相册（AlbumMetadataManager）
 * 各写一遍这条顺序，任一改动都可能把顺序弄反却无人察觉。这里把顺序写死一处。
 *
 * 两个入口分别对应两种既有节奏：
 * - [deleteImages]：图片删除，每次删完立即 [onDeleted]（刷新统计 + 提示）。
 * - [deleteFilesOnly]：删相册用。多个相册要删完后**统一**刷新一次，故本入口只做归档 + 删文件，
 *   不触发 [onDeleted]；调用方在循环外自行刷新与提示（保持原有时序）。
 */
class MediaDeletion(
    /** 标签归档（挂起，需在文件删除前完成）。 */
    private val archive: suspend (List<ImageItem>) -> Unit,
    /** 真正的文件删除，返回操作结果（成功与否由调用方决定刷新与提示）。 */
    private val fileDeleter: suspend (List<ImageItem>) -> DeletionResult,
    /** 一次删除完成后的回调（图片删除：刷新 + 提示）。 */
    private val onDeleted: (DeletionResult) -> Unit,
) {

    /** 删除图片：归档 → 删文件 → 回调刷新。顺序固定，不随调用方变化。 */
    suspend fun deleteImages(images: List<ImageItem>) {
        archive(images)
        val result = fileDeleter(images)
        onDeleted(result)
    }

    /**
     * 只归档 + 删文件，不回调刷新。
     * 供「多个相册删完统一刷新」的场景复用同一顺序不变量，而无须逐条刷新。
     */
    suspend fun deleteFilesOnly(images: List<ImageItem>): DeletionResult {
        archive(images)
        return fileDeleter(images)
    }

    /** 已归档过的情况：跳过归档，只删文件。供「提前归档」的调用方复用。 */
    suspend fun deleteFilesArchived(images: List<ImageItem>): DeletionResult =
        fileDeleter(images)
}

/** 删除结果（与 FileOperationManager.OperationResult 解耦，便于纯逻辑测试）。 */
data class DeletionResult(
    val success: Boolean,
    val message: String = "",
)
