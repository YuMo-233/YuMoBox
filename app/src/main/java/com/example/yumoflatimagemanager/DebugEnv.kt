package com.example.yumoflatimagemanager

/**
 * Debug 环境的统一判定入口。
 *
 * 为什么存在：AI 调试优化项（滚动条常驻、调试面板、动画压制等）需要统一的 debug 开关，
 * 后续所有此类能力都从这里读，而不是到处散落 BuildConfig.DEBUG 判断，方便全局收口。
 */
object DebugEnv {
    /** 是否为 debug 构建（AI 调试优化项在此构建下生效，release 不受任何影响） */
    val isDebug: Boolean = BuildConfig.DEBUG
}