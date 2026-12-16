package com.example.yumoflatimagemanager.startup

import android.os.SystemClock
import android.os.Trace
import android.util.Log
import androidx.annotation.VisibleForTesting

/**
 * 首页封面里程碑埋点：度量「开屏图（上次首页快照）开始消失 → 首屏相册条目封面全部显示」的耗时。
 *
 * 为什么需要它：这是本次性能目标的**自定义指标**，标准 StartupTimingMetric 只给
 * 「进程启动→首帧/完全绘制」，量不到「快照消失后多久封面铺满」。用 [Trace] 段 + logcat 时间戳双通道：
 * - Trace 段 `yumo_snapshot_to_covers` 供 macrobenchmark 的 TraceSectionMetric 采集（需 profileable）；
 * - logcat TAG `PerfMark` 的两条时间戳供无 macrobenchmark 时用 adb 手工算差值。
 *
 * 只做埋点，不改任何业务行为。Trace 段在同一线程（主线程）成对 begin/end，避免跨线程不平衡崩溃。
 *
 * 日志用 `Log.w` 而非 `i/d`：release 变体的 R8 规则会删掉 v/i/d（见 `app/proguard-rules.pro`），
 * 那样这条指标只能在 benchmark 变体上靠 macrobenchmark 跑（一轮数分钟）。用 w 能在 release
 * 包上直接读，两次启动各一行，代价可忽略。注意这条是**度量口径**的一部分，删掉会让验收无法复核。
 */
object HomeCoverMilestone {
    const val TRACE_NAME = "yumo_snapshot_to_covers"
    const val LOG_TAG = "PerfMark"

    private var started = false
    private var finished = false

    /** 开屏图开始淡出（即将被首页内容替换）时调用。幂等：重复调用只生效一次。 */
    fun onSnapshotFadeStart() {
        if (started) return
        started = true
        Trace.beginSection(TRACE_NAME)
        Log.w(LOG_TAG, "snapshot_fade_start=${SystemClock.uptimeMillis()}")
    }

    /**
     * 首屏相册条目封面全部显示完成时调用。
     * 若快照从未开始淡出（首次安装没有快照），仍补齐 trace 平衡，避免 endSection 配不上。
     *
     * @param reportFullyDrawn 交回给 Activity 的 `reportFullyDrawn()`（驱动 StartupTimingMetric 的
     *   timeToFullDisplayMs）。以回调传入而不是持有 Activity，避免可复用组件反向依赖 Activity。
     */
    fun onFirstScreenCoversLoaded(reportFullyDrawn: () -> Unit) {
        if (finished) return
        finished = true
        if (!started) onSnapshotFadeStart()
        Trace.endSection()
        // 验收原文的口径是「点击图标 → 封面全部显示」，而上面对比的两条时间戳只覆盖
        // 「快照淡出 → 封面就位」这一段，把启动本身排除在外。补一条以进程启动为起点的总时长，
        // 否则这个指标会被读成"从点图标起"，比真实体验快一截。
        val sinceProcessStart = runCatching {
            SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis()
        }.getOrNull()
        Log.w(LOG_TAG, "covers_loaded=${SystemClock.uptimeMillis()} since_process_start_ms=$sinceProcessStart")
        reportFullyDrawn()
    }

    /** 仅供测试：重置状态，便于在单测/复用 Activity 场景下重复测量。 */
    @VisibleForTesting
    fun reset() {
        started = false
        finished = false
    }
}
