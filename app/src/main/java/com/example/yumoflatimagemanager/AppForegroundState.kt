package com.example.yumoflatimagemanager

import android.app.Application
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 进程级前台状态。
 *
 * 为什么需要：[MediaContentManager] 的 ContentObserver 只要 MediaStore 有变动就会触发一次
 * 全量重扫（MediaStore 查询 + 相册重排）。退到后台后（尤其云端同步、批量下载在写盘）这些
 * 重扫没有任何收益——没人看界面，却照样吃 CPU/电，是发热与耗电（DF/PW 组）的主要来源之一。
 *
 * 做法：后台期间只把"有变动"记成脏标记，回到前台再补一次重扫，既不丢数据也不空转。
 */
object AppForegroundState {

    private const val TAG = "AppForegroundState"

    /** 当前是否处于前台。默认 false，由 ProcessLifecycleOwner 的 onStart/onStop 维护。 */
    @Volatile
    var isForeground: Boolean = false
        private set

    /**
     * 是否已经收到过一次真实的生命周期状态。
     *
     * 单元测试/未注册场景下生命周期永远不会回调；此时必须按"前台"处理，保持改动前的行为，
     * 否则后台降级逻辑会在没人报告状态的进程里把重扫永久压住。
     */
    @Volatile
    private var stateKnown: Boolean = false

    /** 确认处于后台：只有明确收到过生命周期状态且当前不是前台时才为 true。 */
    val isBackgroundConfirmed: Boolean
        get() = stateKnown && !isForeground

    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    private var registered = false

    /** 在 Application.onCreate 里调用一次；重复调用安全。 */
    fun register(app: Application) {
        if (registered) return
        registered = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                setForeground(true)
            }

            override fun onStop(owner: LifecycleOwner) {
                setForeground(false)
            }
        })
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    private fun setForeground(foreground: Boolean) {
        // 首次回调即使值相同也要置位 stateKnown 并广播，否则首帧后台->前台转换会被吞掉
        val wasKnown = stateKnown
        stateKnown = true
        if (isForeground == foreground && wasKnown) return
        isForeground = foreground
        listeners.forEach { listener ->
            // 单个订阅者抛异常不能影响其它人（也不能打断 Lifecycle 回调）
            runCatching { listener(foreground) }
                .onFailure { Log.w(TAG, "foreground listener failed: ${it.message}") }
        }
    }
}
