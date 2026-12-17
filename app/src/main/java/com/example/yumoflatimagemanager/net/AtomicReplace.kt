package com.example.yumoflatimagemanager.net

import android.util.Log
import java.io.File

/**
 * 把已写好的 [tmp] 原子替换到 [sink]（下载收尾用）。全应用唯一实现：云图下载与应用内更新
 * APK 下载共用。云图侧 `GraphClientManager.replaceWithBackup` 保留为薄转发，既有单测
 * （ReplaceWithBackupTest）继续覆盖此处行为。
 *
 * **为什么不直接 `sink.delete()` 再 rename**：那不是原子替换。rename 一旦失败
 * （跨挂载点、权限、目标被占用），旧文件已删、新文件没到位 → 两端皆失，用户的图就没了。
 *
 * 正确顺序：旧文件先改名为 `.bak` → tmp rename 到位 → 删 `.bak`。
 * 中途任何一步失败都能靠 `.bak` 回滚，最坏保留旧内容。
 *
 * @return null = 成功；否则是需要返回给调用方的错误描述
 */
object AtomicReplace {

    private const val TAG = "AtomicReplace"

    fun replaceWithBackup(tmp: File, sink: File): String? {
        val backup = File(sink.parentFile, sink.name + ".bak")
        val hadOld = sink.exists()
        if (hadOld) {
            backup.delete() // 清掉上一轮可能残留的 .bak
            if (!sink.renameTo(backup)) {
                // 连改名都失败：退回原地覆盖写。此时旧内容会被新内容替换，
                // 但至少结果是"完整的新文件"，而不是"旧的被删、新的没到"。
                Log.w(TAG, "旧文件改名 .bak 失败，退回覆盖写：${sink.name}")
                tmp.copyTo(sink, overwrite = true)
                tmp.delete()
                return null
            }
        }
        if (!tmp.renameTo(sink)) {
            // tmp 没到位：把旧文件改回去，保证"失败后旧内容仍在"
            if (hadOld) backup.renameTo(sink)
            tmp.delete()
            return "下载后重命名失败"
        }
        if (hadOld) backup.delete()
        return null
    }
}