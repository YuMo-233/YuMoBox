package com.example.yumoflatimagemanager.data

/**
 * 主页相册网格滚动位的**进程内会话记忆**：同一会话里「从哪进相册、退回就回哪」的权威来源。
 *
 * 为什么不直接靠磁盘（[com.example.yumoflatimagemanager.feature.media.manager.MediaActionsImpl]
 * 的 `gridScrollPositions["default"]`）：磁盘写有两条保护云端配置的红线守卫——「无变化不写」与
 * 「(0,0) 不写」。用户从底部快速滚回顶部、立刻点进相册时，离开页面那一刻的真实位置恰是 (0,0)，
 * 被守卫拒绝落盘；磁盘里仍是旧底部位置，退回主页就按它回弹。
 *
 * 这两条守卫不能删（无配置启动会造出 album.json 覆盖云端配置），所以会话内改记在内存：
 * 内存不落盘、不受守卫约束，**顶部的 (0,0) 就是有效位置**；进程结束自然消失。
 * 磁盘值只服务冷启动/进程重建，[resolveForRestore] 只在没有会话记忆时回落到它。
 */
class AlbumsGridScrollMemory {

    @Volatile
    private var remembered: ScrollPosition? = null

    /** 记住当前实时位置。**含 (0,0)**：回到顶部同样是用户的有效位置，不能像磁盘那样被守卫丢弃。 */
    fun remember(position: ScrollPosition) {
        remembered = position
    }

    /** 本会话记住的位置；冷启动尚未滚动过（或已被 [clear] 作废）时为 null。 */
    fun peek(): ScrollPosition? = remembered

    /** 冷启动清盘时一并作废：避免上一会话的内存值把「冷启动从顶部开始」的语义顶掉。 */
    fun clear() {
        remembered = null
    }

    /** 恢复时的取值顺序：会话内存优先；没有记忆（冷启动/进程重建）才用磁盘。 */
    fun resolveForRestore(disk: ScrollPosition): ScrollPosition = remembered ?: disk

    companion object {
        /**
         * 进程级单例：Activity 在非冷启动下被重建时仍属同一会话，语义必须与静态持有者一致；
         * 冷启动（新进程）天然是空记忆。
         */
        val shared = AlbumsGridScrollMemory()
    }
}