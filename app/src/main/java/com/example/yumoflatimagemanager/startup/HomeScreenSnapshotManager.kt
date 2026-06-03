package com.example.yumoflatimagemanager.startup

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import android.view.View
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object HomeScreenSnapshotManager {
    private const val TAG = "HomeScreenSnapshot"
    private const val SNAPSHOT_FILE = "home_snapshot.jpg"
    private const val COMPRESSION_QUALITY = 85

    private var snapshotFile: File? = null

    fun initialize(context: Context) {
        snapshotFile = File(context.filesDir, SNAPSHOT_FILE)
    }

    fun captureSnapshot(view: View) {
        val file = snapshotFile ?: run {
            Log.e(TAG, "未初始化，无法截屏")
            return
        }

        try {
            val width = view.width
            val height = view.height
            Log.d(TAG, "准备截屏: view尺寸=${width}x${height}, 目标文件=${file.absolutePath}")
            if (width <= 0 || height <= 0) {
                Log.w(TAG, "View 尺寸无效，跳过截屏")
                return
            }

            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            try {
                view.draw(canvas)
            } catch (e: IllegalArgumentException) {
                if (e.message?.contains("hardware bitmap") == true) {
                    Log.w(TAG, "硬件位图冲突，尝试备用方案")
                    // 尝试先绘制到中间位图再转换
                    try {
                        view.isDrawingCacheEnabled = true
                        view.buildDrawingCache(true)
                        val cacheBitmap = view.drawingCache
                        if (cacheBitmap != null) {
                            val swCanvas = Canvas(bitmap)
                            swCanvas.drawBitmap(cacheBitmap, 0f, 0f, null)
                        }
                    } finally {
                        view.destroyDrawingCache()
                        view.isDrawingCacheEnabled = false
                    }
                } else {
                    throw e
                }
            }

            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, COMPRESSION_QUALITY, out)
            }
            bitmap.recycle()
            
            val fileSize = file.length()
            Log.d(TAG, "主页快照截屏成功: ${file.absolutePath}, 文件大小=${fileSize} bytes")
        } catch (e: Exception) {
            Log.e(TAG, "截屏失败: ${e.message}", e)
        }
    }

    fun loadSnapshot(): Bitmap? {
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
            val bitmap = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap != null) {
                Log.d(TAG, "快照加载成功: ${bitmap.width}x${bitmap.height}")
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
}
