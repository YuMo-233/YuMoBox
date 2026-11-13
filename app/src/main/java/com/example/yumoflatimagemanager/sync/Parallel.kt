package com.example.yumoflatimagemanager.sync

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 云同步并发度（保守档）。
 *
 * 取值权衡：OneDrive 个人版按「账号+应用」维度限流，并发越高越容易撞 429（靠 [retrying] 兜底，
 * 但退避会拖慢总时长）。这几档是「提速」与「不触发限流」的折中，实测可调。
 *
 * **回滚开关**：把下面任意值改成 1，[mapConcurrent]/[forEachConcurrent] 即退化为等价串行
 * （`Semaphore(1)` 逐个拿锁），无需 revert 代码。
 */
object SyncConcurrency {
    /** 照片下载：大字节流，4 路已能显著压缩总时长，再高内存里会同时挂多份 MB 级 buffer。 */
    const val MEDIA_DOWNLOAD = 4

    /** 照片上传：每张含 PUT（+ 可能的 PATCH），且单文件大分片仍串行，3 路安全。 */
    const val MEDIA_UPLOAD = 3

    /** 自动 reconcile：与前台下载可能叠加，取与下载一致的保守值。 */
    const val RECONCILE = 3

    /** 配置同步：全是数 KB 小 JSON（PUT/PATCH/GET），单请求短，可略高。 */
    const val CONFIG_SYNC = 6

    /** 列目录/元数据预取（多相册、多目标目录并行列举）。 */
    const val LIST_PREFETCH = 4
}

/**
 * 受控并发映射：最多 [concurrency] 个 [block] 同时在飞，返回结果**与输入同序**（按 input 顺序）。
 *
 * 用在「一批互相独立的项，逐个做网络/磁盘 IO」的场景。因为 `async` 列表保持输入顺序、
 * `awaitAll` 按序返回，所以上层无需再排序（保序红线依赖此性质）。
 *
 * **约定：block 不得抛异常**——失败请编码进返回值（如 `GraphResult.Err` / `null` / 结果对象），
 * 否则一个子任务异常会取消整个 `coroutineScope`、拖垮整批（云同步要的是「单张失败不影响其它」）。
 */
suspend fun <T, R> Iterable<T>.mapConcurrent(
    concurrency: Int,
    block: suspend (T) -> R
): List<R> {
    val sem = Semaphore(concurrency.coerceAtLeast(1))
    return coroutineScope {
        this@mapConcurrent.map { item ->
            async { sem.withPermit { block(item) } }
        }.awaitAll()
    }
}

/** 同 [mapConcurrent]，但不收集结果，仅等待全部完成。 */
suspend fun <T> Iterable<T>.forEachConcurrent(
    concurrency: Int,
    block: suspend (T) -> Unit
) {
    mapConcurrent(concurrency) { block(it) }
}
