package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.DebugEnv

/**
 * 提示条存活时长 = 撤回有效窗口（**单一事实源**）。
 *
 * 为什么两档：debug 包是开发者/AI 直接跑装的，提示一闪而过容易漏看、截图也赶不上，
 * 放长到 30 秒；release 是给用户用的，6 秒足够读完又给足后悔时间。
 *
 * 为什么要和撤回窗口共用同一个常量：提示条一消失，用户就看不到"撤回"按钮了，
 * 此时若撤回仍有效（旧实现是提示 4 秒走、撤回 5 秒内有效），第 4~5 秒点撤回会没反应。
 * 让"提示条活多久"直接等于"撤回管多久"，两者天然对齐，不再各写一个魔数。
 */
object NoticeDurations {
    /** 提示条自动消失的时间，同时也是删除撤回窗口。 */
    val countdownMillis: Long = if (DebugEnv.isDebug) 30_000L else 6_000L
}
