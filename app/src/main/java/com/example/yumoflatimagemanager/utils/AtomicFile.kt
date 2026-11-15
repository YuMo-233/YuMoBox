package com.example.yumoflatimagemanager.utils

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 原子写文本文件：先写同目录 `.tmp`，再 rename 覆盖目标。
 *
 * **为什么需要**：直接 `FileOutputStream(target)` 会先截断目标再写。进程在写到一半时被杀
 * （或 OOM、或用户强退），磁盘上就留下**半截 JSON**。读取方解析失败 → 当作"文件不存在"，
 * 表现为用户的标签/标签组/回收站档案凭空消失；更糟的是云同步会把半截文件原样上传，
 * 污染云端那份。
 *
 * rename 在同一个文件系统内是原子的：最坏情况是"旧文件还在"，绝不会出现"半个文件"。
 *
 * 已有的正确实现见 `ConfigManager.writeConfig`（真机教训驱动），本工具把它抽出来供
 * 标签/标签组/回收站/墓碑共用，避免每处各写一遍。
 */
object AtomicFile {

    private const val TAG = "AtomicFile"

    /** `.tmp` 后缀。与 [ConfigManager][com.example.yumoflatimagemanager.data.ConfigManager] 保持一致。 */
    private const val TMP_SUFFIX = ".tmp"

    /**
     * 原子写入 [text] 到 [target]。
     *
     * @return true = 写入成功（tmp 已 rename 到位，或降级覆盖写成功）
     */
    fun writeText(target: File, text: String): Boolean {
        return try {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + TMP_SUFFIX)
            FileOutputStream(tmp).bufferedWriter().use { it.write(text) }
            if (tmp.renameTo(target)) {
                true
            } else {
                // 极少数文件系统（某些 FUSE / 挂载点）rename 会失败：退回覆盖写。
                // 仍比丢数据好——此时至少内容正确，只是失去了"中断不留半截"的保证。
                Log.w(TAG, "rename 失败，退回覆盖写：${target.absolutePath}")
                FileOutputStream(target).bufferedWriter().use { it.write(text) }
                tmp.delete()
                true
            }
        } catch (e: IOException) {
            Log.e(TAG, "原子写失败 ${target.absolutePath}: ${e.message}", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "原子写异常 ${target.absolutePath}: ${e.message}", e)
            false
        }
    }
}
