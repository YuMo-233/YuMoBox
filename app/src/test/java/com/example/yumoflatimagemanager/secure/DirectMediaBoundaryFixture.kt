package com.example.yumoflatimagemanager.secure

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * [DirectMediaBoundaryTest] 的共用夹具：授权、等待开关回调、按媒体扩展名清点文件与内容。
 *
 * 只断言「哪一层、哪个文件、什么内容」，不假设私密落点的具体命名：落点一律向
 * [SecureModeManager.resolvePrivateAlbumDir] 询问，避免把实现细节写死在断言里。
 */
internal object DirectMediaBoundaryFixture {

    private val mediaExtensions = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic",
        "mp4", "mkv", "mov", "avi",
        "mp3", "wav", "m4a", "flac"
    )

    fun grantMediaPermissions(context: Application) {
        shadowOf(context.applicationContext as android.app.Application).grantPermissions(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO
        )
    }

    /** 拨一次开关并等回调落地；返回回调结果（可能为 null 表示超时），由用例决定怎么断言。 */
    fun toggle(context: Context, target: Boolean, timeoutSeconds: Long = 10): Boolean? {
        var result: Boolean? = null
        SecureModeManager.toggleSecureModeAsync(context, target) { result = it }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (result == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (result == null) Thread.sleep(10)
        }
        return result
    }

    fun write(dir: File, name: String, content: String): File {
        if (!dir.exists()) dir.mkdirs()
        return File(dir, name).apply { writeText(content) }
    }

    /** 目录内（含下级）的媒体文件。 */
    fun mediaFiles(dir: File): List<File> =
        dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in mediaExtensions }
            .toList()

    /** 目录内（含下级）媒体文件的内容，按文件名排序，方便逐张核对。 */
    fun contentsOf(dir: File): List<String> =
        mediaFiles(dir).sortedBy { it.name }.map { it.readText() }

    /**
     * 整棵外部存储里的媒体内容清单，用来核对「没有丢文件、也没有多出副本」。
     * [excluded] 是应用自己的配置目录，里面的记录不属于相册媒体。
     */
    fun mediaContentsUnder(root: File, excluded: File): List<String> =
        root.walkTopDown()
            .onEnter { it != excluded }
            .filter { it.isFile && it.extension.lowercase() in mediaExtensions }
            .map { it.readText() }
            .sorted()
            .toList()
}
