package com.example.yumoflatimagemanager.feature.viewer

/**
 * 「刚拍完、还在写盘」的判定（性能规范 §5.3）。
 *
 * **要解决的现象**：拍完照立刻点开，文件头可能已经落了但像素数据还没写完。此时去解码，
 * 得到的是半张图、纯色块，或者干脆失败。用户看到的是"这张照片坏了"。
 *
 * **判定方式**：文件最后修改时间距今落在 `(0, 阈值)` 内，就当作"正在保存中"，
 * 此时**不急着解高清**，先让占位图（缩略图 / 模糊图）顶着，过一小会儿再重试。
 *
 * **为什么两套阈值**：
 * - 常规窗口约两分钟：覆盖"拍完——系统扫描——写入媒体库"这一整段，此期间点开都算新鲜文件。
 * - 窄窗口约十秒：只覆盖"相机进程刚写完、文件句柄可能还没释放"的最危险一小段。
 *   窄窗口命中时推迟更短，避免为了防御极少数情况让用户白等。
 *
 * **时钟回拨**：`now - mtime` 为负数说明设备时间被调过（或文件来自未来时间戳）。
 * 这种情况**不判为正在写盘**——宁可正常显示一张可能不完整的图，也不要让用户莫名等很久。
 */
object WritingWindowPolicy {

    /** 常规窗口：两分钟内修改过的文件视为"可能正在保存"。 */
    const val WIDE_WINDOW_MS = 120_000L

    /** 窄窗口：十秒内修改过的文件，几乎肯定还在写。 */
    const val NARROW_WINDOW_MS = 10_000L

    /** 推迟上限：无论如何不超过它，避免文件时间戳异常导致长时间白等。 */
    const val MAX_DELAY_MS = 2_000L

    /**
     * 该文件是否"刚被写过、可能还在保存"。
     *
     * @param now 当前时间（毫秒，与 [mtime] 同一时钟）。
     * @param mtime 文件最后修改时间；未知时传 ≤0，恒判 false。
     * @param window 判定窗口，取 [WIDE_WINDOW_MS] 或 [NARROW_WINDOW_MS]。
     */
    fun isRecentlyWritten(now: Long, mtime: Long, window: Long = WIDE_WINDOW_MS): Boolean {
        if (mtime <= 0L || window <= 0L) return false
        val delta = now - mtime
        return delta in 1..window
    }

    /**
     * 命中"正在写盘"时应当推迟多久再解高清。
     *
     * 推迟量 = **距离窗口结束的剩余时间**（`window - (now - mtime)`），夹在 `[0, MAX_DELAY_MS]`。
     * 取剩余时间而不是固定值：文件已经写了 9.9 秒（窄窗口剩 0.1 秒）时没必要再等满一整档，
     * 真正需要防的是"刚刚开始写"的那一小段。
     *
     * 未命中任一窗口返回 0（立刻解，行为与改造前一致）。
     */
    fun delayBeforeShowMs(now: Long, mtime: Long): Long {
        if (mtime <= 0L) return 0L
        val delta = now - mtime
        if (delta <= 0L) return 0L
        val window = when {
            delta <= NARROW_WINDOW_MS -> NARROW_WINDOW_MS
            delta <= WIDE_WINDOW_MS -> WIDE_WINDOW_MS
            else -> return 0L
        }
        return (window - delta).coerceIn(0L, MAX_DELAY_MS)
    }
}
