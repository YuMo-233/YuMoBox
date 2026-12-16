package com.example.yumoflatimagemanager.sync.engine

/**
 * 双向同步的状态机（对齐并扩展 [com.example.yumoflatimagemanager.sync.CloudUploader.UploadState]）。
 *
 * 经 StateFlow 暴露给设置页，实现"同步中/已同步/失败"对用户可见、失败可重试。
 */
sealed class SyncState {
    object Idle : SyncState()

    /** 已触发、正在取 token / 列目录，尚未拿到计划（给 UI 一个"立刻有反应"的信号）。 */
    object Preparing : SyncState()

    data class Running(
        val done: Int,
        val total: Int,
        val current: String?,
        val uploaded: Int,
        val downloaded: Int,
        val deleted: Int,
        val skipped: Int,
        val failed: Int
    ) : SyncState()

    data class Finished(
        val uploaded: Int,
        val downloaded: Int,
        val deleted: Int,
        val failed: List<String>,
        val durationMs: Long
    ) : SyncState()

    /** @param retryable 是否值得重试（网络/服务端错误为 true，未登录/配置错误为 false）。 */
    data class Failed(val message: String, val retryable: Boolean) : SyncState()
}
