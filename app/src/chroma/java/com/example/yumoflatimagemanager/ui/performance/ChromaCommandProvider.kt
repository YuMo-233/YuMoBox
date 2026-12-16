package com.example.yumoflatimagemanager.ui.performance

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * 色度验收命令入口（adb 通道）。
 *
 * 为什么不用 BroadcastReceiver：vivo S15 (Android 14) 对 uid=2000(shell) 发往
 * manifest 注册接收器的广播在 enqueue 阶段就按"后台执行"拦截（dumpsys 里
 * `skipped by policy at enqueue: Background execution not allowed`），即使
 * --receiver-foreground、deviceidle 白名单、doze 关闭都拦。而
 * `adb shell content call` 走 Binder 直接进进程，同一策略体系下实测放行。
 *
 * 只存在于 chroma 源集，其它变体的清单没有此组件，类无引用被 R8 删除；
 * call() 里的 CHROMA 守卫是双保险。
 */
class ChromaCommandProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(authority: String, method: String, arg: String?, extras: Bundle?): Bundle? {
        if (!com.example.yumoflatimagemanager.BuildConfig.CHROMA) return null
        val m = method ?: return null
        // 读事件：method="dump" → 全部事件；"get:<kind>" → 某类事件最新一条；"clearlog" → 清缓冲。
        // vivo 对非 debuggable 包抑制 logcat，事件真源在进程内缓冲（见 ChromaProbe.eventLog）。
        when {
            m == "dump" -> return Bundle().apply {
                putString("events", ChromaProbe.dumpEvents())
            }
            m.startsWith("get:") -> return Bundle().apply {
                putString("event", ChromaProbe.eventOfKind(m.removePrefix("get:")))
            }
            m == "clearlog" -> {
                ChromaProbe.clearEvents()
                return Bundle().apply { putString("ack", "ok") }
            }
        }
        // 命令：method 形如 "cmd:profile:10:3000:tag" —— content call 只有一个 method 槽，
        // 把整条命令塞在这里；解析交给 ChromaProbe.onCommand
        val parts = m.split(":")
        if (parts.isEmpty() || parts[0] != "cmd") return null
        ChromaProbe.onCommand(
            cmd = parts.getOrNull(1) ?: return null,
            rows = parts.getOrNull(2)?.toIntOrNull() ?: 10,
            durationMs = parts.getOrNull(3)?.toLongOrNull() ?: 5_000L,
            count = parts.getOrNull(4)?.toIntOrNull() ?: 0,
            tag = parts.getOrNull(5) ?: "",
        )
        return Bundle().apply { putString("ack", "ok") }
    }

    // 以下为 ContentProvider 必须实现但本通道不使用的只读桩
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?): Int = 0
}
