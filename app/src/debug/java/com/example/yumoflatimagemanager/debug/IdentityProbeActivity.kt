package com.example.yumoflatimagemanager.debug

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Log
import com.example.yumoflatimagemanager.data.cache.ImageHashCache
import com.example.yumoflatimagemanager.utils.SyncRoot
import com.example.yumoflatimagemanager.utils.VideoIdentityUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * 身份一致性探针（仅 debug 构建）。
 *
 * 用途：验证「内容身份」是否跨设备稳定——这是"换机后标签仍能对上"的唯一前提（见 ADR 0006）。
 * 对指定目录里的每个图片/视频计算内容身份（图片 = 像素哈希，视频 = 封面帧 dHash），
 * 连同文件大小写进 CSV，供两台设备逐行比对。
 *
 * 用法：
 * ```
 * adb shell am start -n com.example.yumoflatimagemanager.debug/com.example.yumoflatimagemanager.debug.IdentityProbeActivity \
 *     --es dir /sdcard/Pictures/probe
 * ```
 * 结果：`/sdcard/YuMoBox/identity_probe_<机型>.csv`
 *
 * 判定标准：
 * - 两台设备上**同名文件的 size 与 identity 全部一致** → 身份跨设备稳定，可放心依赖；
 * - 出现不一致 → 按 ADR 0006 退化为"视频只靠地址"，并把不一致样本留档。
 */
class IdentityProbeActivity : Activity() {

    private companion object {
        const val TAG = "IdentityProbe"

        val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
        val VIDEO_EXTS = setOf("mp4", "mkv", "avi", "mov", "3gp", "webm", "m4v", "ts")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dirPath = intent.getStringExtra("dir")
            ?: Environment.getExternalStorageDirectory().absolutePath
        val limit = intent.getStringExtra("limit")?.toIntOrNull() ?: 300

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                runProbe(dirPath, limit)
            } catch (e: Exception) {
                Log.e(TAG, "探针执行失败", e)
            } finally {
                finish()
            }
        }
    }

    private suspend fun runProbe(dirPath: String, limit: Int) {
        val dir = File(dirPath)
        if (!dir.isDirectory) {
            Log.e(TAG, "目录不存在：$dirPath")
            return
        }
        ImageHashCache.initialize(this)

        val files = dir.listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.name }
            ?.take(limit)
            ?: emptyList()

        val rows = ArrayList<String>(files.size + 1)
        rows.add("name,size,type,identity")

        var ok = 0
        var failed = 0
        for (file in files) {
            val ext = file.extension.lowercase()
            val isVideo = ext in VIDEO_EXTS
            if (!isVideo && ext !in IMAGE_EXTS) continue

            val uri = Uri.fromFile(file)
            val size = file.length()
            val identity = try {
                if (isVideo) {
                    VideoIdentityUtils.computeFrameDHash(this, uri)
                } else {
                    ImageHashCache.getOrComputeHash(this, uri)
                }
            } catch (e: Exception) {
                null
            }

            if (identity == null) {
                failed++
                Log.w(TAG, "身份计算失败：${file.name}")
            } else {
                ok++
            }
            rows.add("${file.name},$size,${if (isVideo) "video" else "image"},${identity ?: "FAILED"}")
        }

        val outDir = File(Environment.getExternalStorageDirectory(), SyncRoot.ROOT_NAME)
        if (!outDir.exists()) outDir.mkdirs()
        val model = Build.MODEL.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val outFile = File(outDir, "identity_probe_$model.csv")
        outFile.writeText(rows.joinToString("\n"), Charsets.UTF_8)

        Log.i(TAG, "探针完成：成功 $ok 条，失败 $failed 条，输出 ${outFile.absolutePath}")
        Log.i(TAG, "设备：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    }
}
