package com.example.yumoflatimagemanager.sync.media

import kotlinx.coroutines.sync.Mutex

/**
 * 云媒体**上传通道**的全局互斥门。
 *
 * **存在理由（真机 409）**：接入（`MediaCloudUploader`）与自动同步（`MediaSyncReconciler`）
 * 是两条独立的上传路径。用户点"接入"时若同步的 reconcile 也在传同一张图，两边各建一个
 * Graph 上传会话 → 后到者 409 `resourceModified`（全片分片上传失败）。
 * 大图分片慢、又常是用户手动点接入时正好撞上，故真机上"只有最大那张失败"。
 *
 * 解法（消除危险动作，而非事后重试）：**同一时刻只允许一路在做云媒体上传**。
 * - 接入、释放前上传（用户显式动作）：[acquire] 挂起等待，轮到自己再传；
 * - reconcile（机会式后台）：[tryAcquire]，拿不到就**整轮让路**（跳过本次，下一轮补），
 *   绝不等——避免把 15 分钟周期任务卡死。
 *
 * 只在**上传**范畴互斥；下载/删除/移动不经此门（它们与上传不冲突同一文件）。
 */
object MediaUploadGate {

    private val mutex = Mutex()

    /** 挂起等待独占上传通道（用户显式动作）。用完必须 [release]（放 finally）。 */
    suspend fun acquire() = mutex.lock()

    /** 尝试独占；成功 true（用完须 [release]），失败 false（调用方应让路）。 */
    suspend fun tryAcquire(): Boolean = mutex.tryLock()

    /** 释放上传通道。 */
    fun release() = mutex.unlock()
}
