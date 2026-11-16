package com.example.yumoflatimagemanager.startup

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.Window
import java.io.File
import java.io.FileOutputStream

object HomeScreenSnapshotManager {
    private const val TAG = "HomeScreenSnapshot"
    private const val SNAPSHOT_FILE = "home_snapshot.jpg"
    private const val COMPRESSION_QUALITY = 60

    private var snapshotFile: File? = null

    fun initialize(context: Context) {
        snapshotFile = File(context.filesDir, SNAPSHOT_FILE)
    }

    fun captureSnapshot(activity: Activity) {
        val file = snapshotFile ?: run {
            Log.e(TAG, "未初始化，无法截屏")
            return
        }
        val window = activity.window ?: run {
            Log.e(TAG, "window为null")
            return
        }
        val decorView = window.decorView
        val width = decorView.width
        val height = decorView.height
        Log.d(TAG, "准备截屏: 尺寸=${width}x${height}, 目标文件=${file.absolutePath}")
        if (width <= 0 || height <= 0) {
            Log.w(TAG, "View尺寸无效，跳过截屏")
            return
        }

        // 获取状态栏高度，裁剪掉顶部状态栏区域
        val statusBarHeight = getStatusBarHeight(activity)
        val cropHeight = height - statusBarHeight
        Log.d(TAG, "状态栏高度=${statusBarHeight}px, 裁剪后内容高度=${cropHeight}px")

        val bitmap = Bitmap.createBitmap(width, cropHeight, Bitmap.Config.ARGB_8888)
        val location = IntArray(2)
        decorView.getLocationInWindow(location)
        val rect = Rect(
            location[0],
            location[1] + statusBarHeight,
            location[0] + width,
            location[1] + height
        )

        PixelCopy.request(
            window,
            rect,
            bitmap,
            { result ->
                if (result == PixelCopy.SUCCESS) {
                    try {
                        FileOutputStream(file).use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, COMPRESSION_QUALITY, out)
                        }
                        val fileSize = file.length()
                        Log.d(TAG, "主页快照截屏成功: ${file.absolutePath}, 大小=${fileSize} bytes")
                    } catch (e: Exception) {
                        Log.e(TAG, "保存快照失败: ${e.message}", e)
                    } finally {
                        bitmap.recycle()
                    }
                } else {
                    Log.e(TAG, "PixelCopy失败: result=$result")
                    bitmap.recycle()
                }
            },
            Handler(Looper.getMainLooper())
        )
    }

    /**
     * 解码首页快照。**应在 IO 线程调用**（整屏 JPEG 解码，主线程调用会拖慢冷启动首帧）。
     *
     * 用 [android.graphics.BitmapFactory.Options.inSampleSize] 按屏幕尺寸采样，而不是 inSampleSize=1
     * 全分辨率解码——快照只需垫在开屏期当背景，没必要解到原始像素。
     */
    fun loadSnapshot(targetWidth: Int = 0, targetHeight: Int = 0): Bitmap? {
        val file = snapshotFile ?: run {
            Log.e(TAG, "未初始化，无法加载快照")
            return null
        }

        return try {
            if (!file.exists()) {
                Log.d(TAG, "快照文件不存在: ${file.absolutePath}")
                return null
            }
            val fileSize = file.length()
            Log.d(TAG, "快照文件存在, 大小=${fileSize} bytes")
            // 先读尺寸再算采样：目标宽高都给了才采样（0 表示按原分辨率）
            var sample = 1
            if (targetWidth > 0 && targetHeight > 0) {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    while (bounds.outWidth / (sample * 2) >= targetWidth &&
                        bounds.outHeight / (sample * 2) >= targetHeight
                    ) {
                        sample *= 2
                    }
                }
            }
            val options = android.graphics.BitmapFactory.Options().apply {
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                inSampleSize = sample
            }
            val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath, options)
            if (bitmap != null) {
                Log.d(TAG, "快照加载成功: ${bitmap.width}x${bitmap.height}, inSampleSize=$sample")
            } else {
                Log.e(TAG, "快照文件解码返回null, 可能文件损坏")
            }
            bitmap
        } catch (e: Exception) {
            Log.e(TAG, "加载快照失败: ${e.message}", e)
            null
        }
    }

    fun hasSnapshot(): Boolean {
        return snapshotFile?.exists() == true
    }

    fun getWindowBackgroundDrawable(context: Context): android.graphics.drawable.BitmapDrawable? {
        val bitmap = loadSnapshot() ?: return null
        return android.graphics.drawable.BitmapDrawable(context.resources, bitmap)
    }

    fun deleteSnapshot() {
        snapshotFile?.delete()
    }

    private fun getStatusBarHeight(context: Context): Int {
        val resourceId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resourceId > 0) context.resources.getDimensionPixelSize(resourceId) else 0
    }
}
