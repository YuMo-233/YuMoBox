package com.example.yumoflatimagemanager.debug

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.provider.MediaStore

/**
 * debug 专用：一键生成"指定张数"的测试相册。
 *
 * 为什么用 MediaStore.insert 而非手写文件：Android Q+ 通过 RELATIVE_PATH 直接插入，
 * MediaStore 会同时真实创建"Pictures/<相册名>/"文件夹并把记录入册，随后 MediaContentManager
 * 的扫描逻辑（BUCKET_DISPLAY_NAME 分组）会自动把它识别成一个 CUSTOM 相册——零数据模型改动，完全复用现有扫描。
 *
 * 图片内容：512×512 纯色底 + 居中白色序号，色相随序号渐变，既简单又让 AI 滚动网格时能按编号确认进度。
 * 本函数是阻塞 IO，须在后台线程调用。
 */
object DebugAlbumGenerator {

    /**
     * 生成 [count] 张测试图片到 Pictures/<albumName>/，返回该相册的文件夹名（即 bucket 名）。
     * @return 生成的相册文件夹名；非 Q 版本未实现时返回 null。
     */
    fun generate(context: Context, albumName: String, count: Int): String? {
        // RELATIVE_PATH / DISPLAY_NAME 分区存储写入自 API 29(Q) 起可用，更低版本无此能力直接放弃
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        if (count <= 0) return null

        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val relativePath = "Pictures/$albumName/"

        for (i in 0 until count) {
            val bitmap = createBitmap(i, count)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "${albumName}_$i.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            }
            val uri = resolver.insert(collection, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                }
            }
            bitmap.recycle()
        }
        return albumName
    }

    /** 纯色底 + 白色序号，色相随 index 在色环上均匀分布 */
    private fun createBitmap(index: Int, total: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (index * 360f / total.coerceAtLeast(1)) % 360f
        canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.90f)))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 96f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        val baseline = 256f - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(index.toString(), 256f, baseline, paint)
        return bitmap
    }
}