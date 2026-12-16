package com.example.yumoflatimagemanager.feature.viewer

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 详情页的解码调度器：**取消 + 并发上限 + OOM 兜底 + 结果投递**的唯一出口。
 *
 * 为什么需要它（改造前的实况）：详情页有四个地方各开裸 `Thread{}` 解码（预览后的高清补帧、
 * 缩放触发的深解码、进入 2 秒后的超清补充、以及标准图路径），互相不知道对方存在：
 * - **无取消**：翻页离开后线程照跑，只在 UI 线程靠 `isAttachedToWindow` 丢弃结果。
 *   连翻十张就是一串没人要的解码在抢 CPU，正是"翻页后新图出得慢"的直接原因。
 * - **无并发上限**：一张图可能同时触发两条路径，多个相册页叠加后线程数不受控。
 * - **OOM 接不住**：原有 `catch (Exception)` 抓不到 `OutOfMemoryError`（它是 `Error`）。
 *
 * 取消做成**协作式**：系统级解码（`BitmapFactory` / `BitmapRegionDecoder`）本质上不可中断，
 * 所以取消不去掐线程，而是保证两件事——① 排队中的任务在开工前发现已取消就直接返回；
 * ② 已开工的任务解完后发现已取消，就**丢弃结果、不投递到主线程**。这样"翻页后旧解码不刷屏"
 * 与"不回主线程"都成立，代价只是线程仍会白跑完当前这一张（无法避免）。
 */
object ViewerDecodeQueue {

    private const val TAG = "ViewerDecodeQueue"

    /**
     * 并发上限。取 2 而不是 CPU 核数：详情页一次只看一张图，并发多了只是互相抢内存带宽，
     * 反而拖慢当前这张。这与网格的 `DecodeThrottle`（按滚动态收放）是两套不同场景。
     */
    private const val MAX_CONCURRENCY = 2

    private val executor = Executors.newFixedThreadPool(MAX_CONCURRENCY) { r ->
        Thread(r, "viewer-decode").apply { isDaemon = true }
    }

    /**
     * 交互优先的单线程执行器。
     *
     * 为什么需要第二条通道：瓦片与整幅解码共用一个 FIFO 时，"拖到一张新页面上放大"这件事
     * 要排在**相邻页预取**和当前页整幅解码后面——那些任务少则几十毫秒、大则上百毫秒，
     * 用户看到的是"手已经松开、画面还在糊着等"。瓦片是**用户正在盯着看的那块区域**，
     * 优先级天然高于"也许一会儿会翻到的邻页"。
     *
     * 单线程而不是多线程：瓦片本来就是同一张图切出来的相邻块，多线程只是抢同一块内存带宽；
     * 串行还能让先投递的粗层先出来。
     */
    private val interactiveExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "viewer-decode-interactive").apply { isDaemon = true }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 每个宿主（PhotoView）的取消令牌。 */
    class Token internal constructor() {
        internal val cancelled = AtomicBoolean(false)
        fun isCancelled(): Boolean = cancelled.get()
    }

    /** 宿主 → 当前令牌。弱引用：ViewHolder 回收后不阻止 GC。 */
    private val tokens: MutableMap<Any, Token> =
        Collections.synchronizedMap(WeakHashMap<Any, Token>())

    /**
     * 为一个宿主创建新令牌；创建时会**先取消该宿主之前的令牌**，
     * 保证同一 PhotoView 不会有两代任务同时写屏（翻页/复用最典型）。
     */
    fun newToken(host: Any): Token {
        cancel(host)
        val token = Token()
        tokens[host] = token
        return token
    }

    fun cancel(host: Any) {
        tokens.remove(host)?.cancelled?.set(true)
    }

    /** 全局取消（Activity 销毁）。 */
    fun cancelAll() {
        val snapshot = synchronized(tokens) { tokens.keys.toList() }
        snapshot.forEach { cancel(it) }
    }

    /**
     * 提交一次解码。
     *
     * @param token 由 [newToken] 获得。
     * @param onResult 在主线程回调；**令牌已取消时不会被调用**。
     * @param task 在后台线程执行，返回要投递的结果（可以是 Bitmap 或 null）。
     */
    fun <T> submit(
        token: Token,
        onResult: (T?) -> Unit,
        task: () -> T?,
    ) = submit(token, interactive = false, onResult = onResult, task = task)

    /**
     * 同上，但可指定走**交互优先通道**（见 [interactiveExecutor]）。
     *
     * @param interactive true 用于"用户已经停在这张图上、正在盯着某块区域等它变清楚"的任务
     *   （瓦片、深解码）。翻页预取、整幅补帧这类"猜用户想要"的任务应传 false。
     */
    fun <T> submit(
        token: Token,
        interactive: Boolean,
        onResult: (T?) -> Unit,
        task: () -> T?,
    ) {
        if (token.isCancelled()) return
        val target = if (interactive) interactiveExecutor else executor
        target.execute {
            // 开工前查一次：排队期间被取消的，连解码都不做
            if (token.isCancelled()) return@execute
            val result = try {
                task()
            } catch (oom: OutOfMemoryError) {
                // OOM 是 Error 不是 Exception：原代码 catch(Exception) 接不住，会直接崩。
                // 这里吞掉并返回 null，由调用方保持当前图不换（"解不动就继续看旧的"）。
                Log.w(TAG, "decode OOM, keep current bitmap", oom)
                null
            } catch (e: Exception) {
                Log.e(TAG, "decode failed: ${e.message}", e)
                null
            }
            // 解完再查一次：期间可能已翻页离开，此时不投递、不刷屏
            if (token.isCancelled()) return@execute
            mainHandler.post {
                if (!token.isCancelled()) onResult(result)
            }
        }
    }
}
