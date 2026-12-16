package com.example.yumoflatimagemanager.ui.performance

import android.util.Log

/**
 * 逐格/逐动画的细粒度埋点开关。
 *
 * 为什么不做成无条件 `Log.w`：首页一屏几十格，每格一行日志，常驻开启会自己变成性能问题
 * （Log 写 socket 有锁）。所以这里用 `Log.isLoggable` 做闸门：
 * - 默认级别 INFO，`DEBUG < INFO` → 默认关闭，线上零开销；
 * - 验收时 `adb shell setprop log.tag.PerfCell DEBUG` 打开，量完 `setprop log.tag.PerfCell NONE` 关掉。
 *
 * 内层仍用 `Log.w` 而不是 `Log.d`：release 变体的 R8 规则会删掉 v/i/d（`app/proguard-rules.pro`），
 * 用 d 的话闸门开了也看不到东西。
 */
object PerfCellLog {
    const val TAG = "PerfCell"

    /** 每次调用都问一次，避免进程内改了 prop 却要重启才生效。 */
    val enabled: Boolean
        get() = Log.isLoggable(TAG, Log.DEBUG)

    inline fun log(message: () -> String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.w(TAG, message())
        }
    }
}
