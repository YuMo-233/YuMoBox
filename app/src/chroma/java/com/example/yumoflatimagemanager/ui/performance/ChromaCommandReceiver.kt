package com.example.yumoflatimagemanager.ui.performance

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 色度验收的命令入口：宿主脚本经 `adb shell am broadcast` 下发指令。
 *
 * 只存在于 chroma 源集——其余变体的清单没有这个组件，类也没有引用，R8 整体删除。
 * onReceive 里的 `BuildConfig.CHROMA` 守卫是双保险：即使有人把本文件挪进 main，
 * 非 chroma 变体也只会得到一段空函数。
 */
class ChromaCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!com.example.yumoflatimagemanager.BuildConfig.CHROMA) return
        ChromaProbe.onCommand(
            cmd = intent.getStringExtra("cmd") ?: return,
            rows = intent.getStringExtra("rows")?.toIntOrNull() ?: 10,
            durationMs = intent.getStringExtra("dur")?.toLongOrNull() ?: 5_000L,
            count = intent.getStringExtra("n")?.toIntOrNull() ?: 0,
            tag = intent.getStringExtra("tag") ?: "",
        )
    }
}
