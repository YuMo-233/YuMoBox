package com.example.yumoflatimagemanager.sync.media

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 进入队列时取快照。释放、删除和移动先持久化意图，再令已排队的任务失效。 */
object CloudTransferGuard {
    private data class Key(val accountId: String?, val remoteId: String)
    private val sequence = AtomicLong()
    private val invalidated = ConcurrentHashMap<Key, Long>()
    private val locks = Array(128) { Any() }

    fun snapshot(): Long = sequence.get()

    fun invalidate(accountId: String?, remoteIds: Collection<String>) {
        for (remoteId in remoteIds) {
            synchronized(lockFor(remoteId)) {
                invalidated[Key(accountId, remoteId)] = sequence.incrementAndGet()
            }
        }
    }

    fun isCurrent(accountId: String?, remoteId: String, snapshot: Long): Boolean =
        (invalidated[Key(accountId, remoteId)] ?: 0L) <= snapshot &&
            (invalidated[Key(null, remoteId)] ?: 0L) <= snapshot

    // 顺序固定为相册锁 → 文件锁。网络请求、摘要计算均在锁外。
    internal fun <T> commit(accountId: String?, remoteId: String, snapshot: Long, block: () -> T): T? =
        synchronized(lockFor(remoteId)) {
            if (isCurrent(accountId, remoteId, snapshot)) block() else null
        }

    private fun lockFor(id: String) = locks[id.hashCode() and (locks.size - 1)]
}
