package com.example.yumoflatimagemanager.media

import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * **解码并发限流器**（对应 性能规范 §7.6「池内许可双档」与 §7.8「多限流器小配额」）。
 *
 * 为什么需要它：本项目的图片请求走 `imageLoader.execute()`，是从**我们自己的 IO 协程**发起的，
 * 而不是 Coil 的 `enqueue`。这带来一个隐患——Coil 内部有自己的调度器做串行化，但我们这层
 * 每格一个协程，一屏几十格同时排队，等于把"谁先解"的决定权交给了线程调度。
 * 极速滚动时可见格子的请求会和刚滚走的、被取消了一半的请求混在一起抢。
 *
 * 做法：在真正发起解码**之前**申请许可（先占线程，再申请"能否开始干活"——与文档一致），
 * 许可数按滚动档位分档，让极速滚动时同时在解的数量严格受限。
 *
 * 为什么不用 `Dispatchers.IO` 的 parallelism 限制：那是全进程共享的，会把文件读写、
 * 云同步、数据库访问一起算进去；我们只该限制"图片解码"这一类。
 */
object DecodeThrottle {

    /**
     * 各档位允许的并发解码数。
     *
     * - LOAD（正常）：[loadPermits] —— 按 CPU 核数取，保证正常滚动/首屏出图够快。
     * - DEFERRED（中速）：2 —— 滚得住就行，把 CPU 让给绘制。
     * - HOLD（极速）：1 —— 只留 1 路，避免任何解码抖动影响帧时间。
     *
     * 注意：HOLD 档格子本身已由 `allowNewDecode=false` 拦掉新解码，
     * 这里的 1 是给"停稳瞬间回落"时的过渡用的，防止一帧内几十格同时解。
     */
    private val loadPermits: Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    /**
     * DEFERRED 档的并发数。取 2：中速滚动每秒滚入约 40 格，单格解码实测 P50 约 40ms，
     * 按吞吐算 2 路够用（实测 P50 占位停留 102ms、超 200ms 的仅 24%）。
     * **实测 3 路与 2 路无差别**（P50 104 vs 102，超时率同为 24%），说明此档瓶颈是主线程绘制
     * 而非解码吞吐，加许可只会多抢 CPU，故保持 2。极速档仍旧只留 1 路。
     */
    private val deferredPermits = 2

    // 三个信号量：宽档 LOAD、中档 DEFERRED、窄档 HOLD。
    // 分开维护而不是"用一个信号量改许可数"，因为改许可数会让已排队者语义混乱。
    private val wide = Semaphore(loadPermits)
    private val mid = Semaphore(deferredPermits)
    private val narrow = Semaphore(1)

    /**
     * 在 [block] 内执行一次解码，按 [mode] 决定并发上限。
     *
     * 许可申请是**可取消的挂起调用**：格子被滚走、协程被取消时，排队中的请求直接退出，
     * 不会占着许可空转（这是"取消的双端游标"在我们这层能落地的那一半）。
     */
    suspend fun <T> withDecodePermit(mode: ScrollLoadMode, block: suspend () -> T): T {
        return when (mode) {
            ScrollLoadMode.LOAD -> wide.withPermit { block() }
            ScrollLoadMode.DEFERRED -> mid.withPermit { block() }
            ScrollLoadMode.HOLD -> narrow.withPermit { block() }
        }
    }

    /** 仅供诊断/测试：当前档位对应的并发上限。 */
    fun permitsFor(mode: ScrollLoadMode): Int = when (mode) {
        ScrollLoadMode.LOAD -> loadPermits
        ScrollLoadMode.DEFERRED -> deferredPermits
        ScrollLoadMode.HOLD -> 1
    }
}
