/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.utils

/**
 * 标签操作后边框闪烁的时长（单一事实源，UI 动画与"何时清理闪烁状态"都读这里）。
 *
 * 用户要求把显示时长提到历史值的 2.5 倍，故基准 [BASE_DISPLAY_MILLIS] 保持历史 4 秒不变，
 * 倍数单独一个常量，改时长改一个数即可，不必在代码里迷路。
 */
object TagFlashTiming {
    /** 历史显示时长（毫秒），只作为倍数的基准，不直接使用。 */
    const val BASE_DISPLAY_MILLIS = 4000L

    /**
     * 标签添加后的整格闪光收束时长（毫秒）：整格半透明闪光色被中心软边圆擦干净、
     * 恰好收束成那圈 3dp 边框所花的时间。之后才开始边框的慢淡。
     */
    const val SWEEP_MILLIS = 500L

    /** 相对历史时长的倍数（用户要求 2.5 倍）。 */
    const val DISPLAY_TIMES = 2.5f

    /** 实际淡出时长：基准 × 倍数 = 10000 毫秒。 */
    val DISPLAY_MILLIS: Long = (BASE_DISPLAY_MILLIS * DISPLAY_TIMES).toLong()

    /** 清除闪烁状态的时间点：先算上开头的整格闪光收束，再比淡出稍晚 200 毫秒，保证动画播完再清。 */
    val CLEAR_AFTER_MILLIS: Long = SWEEP_MILLIS + DISPLAY_MILLIS + 200L
}
