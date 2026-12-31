package com.example.yumoflatimagemanager.secure

import android.content.Context
import android.provider.MediaStore
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** 时间戳只和实际移动的文件一起变更，不在公开目录创建缓存。 */
internal class SecureMediaTimes(private val location: SecureLocations.Location) {
    val file = File(location.hidden, ".ym-times-${location.key}")

    fun capture(context: Context, dir: File): Map<String, Triple<Long, Long, Long>> {
        val result = hashMapOf<String, Triple<Long, Long, Long>>()
        val projection = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATE_TAKEN)
        for (uri in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            try {
                context.contentResolver.query(uri, projection, "${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?",
                    arrayOf(dir.name), null)?.use { rows ->
                    while (rows.moveToNext()) {
                        val path = File(rows.getString(0) ?: continue)
                        if (path.parentFile != dir) continue
                        val added = rows.getLong(1) * 1000L
                        result[path.name] = Triple(rows.getLong(3).takeIf { it > 0 } ?: added, rows.getLong(2) * 1000L, added)
                    }
                }
            } catch (_: Exception) {
                // 部分存储卷不提供时间列，文件自身的修改时间仍随同卷改名保留。
            }
        }
        return result
    }

    fun merge(times: Map<String, Triple<Long, Long, Long>>, moved: Map<String, String>) {
        if (times.isEmpty() || moved.isEmpty()) return
        val entries = moved.mapNotNull { (old, new) -> times[old]?.let { new to it } }.toMap()
        if (entries.isNotEmpty()) update(file, entries)
    }

    companion object {
        private fun cache(dir: File): File? {
            val marker = dir.list()?.singleOrNull { it.startsWith(".ym-") && it.length == 40 } ?: return null
            val key = marker.removePrefix(".ym-")
            if (runCatching { java.util.UUID.fromString(key) }.isFailure) return null
            return File(dir, ".ym-times-$key")
        }

        private fun json(f: File): JSONObject {
            if (!Files.isRegularFile(f.toPath(), NOFOLLOW_LINKS)) return JSONObject()
            return JSONObject(f.readText())
        }

        @Synchronized
        fun load(dir: File): Map<String, Triple<Long, Long, Long>> {
            val result = hashMapOf<String, Triple<Long, Long, Long>>()
            for (f in listOfNotNull(File(dir, ".metadata_cache"), cache(dir))) {
                val data = runCatching { json(f) }.getOrNull() ?: continue
                for (name in data.keys()) {
                    val entry = data.optJSONObject(name) ?: continue
                    result[name] = Triple(entry.optLong("ct"), entry.optLong("mt"), entry.optLong("crt"))
                }
            }
            return result
        }

        fun upsert(dir: File, name: String, times: Triple<Long, Long, Long>) {
            val file = cache(dir) ?: return
            update(file, mapOf(name to times))
        }

        @Synchronized
        private fun update(f: File, times: Map<String, Triple<Long, Long, Long>>) {
            if (f.occupied() && !Files.isRegularFile(f.toPath(), NOFOLLOW_LINKS)) throw IOException("缓存位置冲突")
            val data = json(f)
            for ((name, value) in times) {
                data.put(name, JSONObject().put("ct", value.first).put("mt", value.second).put("crt", value.third))
            }
            val target = AtomicFile(f)
            val stream = target.startWrite()
            try {
                stream.write(data.toString().toByteArray())
                target.finishWrite(stream)
            } catch (error: Exception) {
                target.failWrite(stream)
                throw error
            }
        }
    }
}
