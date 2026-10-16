package com.example.yumoflatimagemanager.feature.watermark

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.WatermarkPreset
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 水印预设主存储（ADR 0012）。
 *
 * 三层结构：
 * - `YuMoBox/config/watermark_presets.json` —— **主存储**。人类可读、可拷贝换机；
 *   Moshi codegen 序列化，每次预设变更全量重写（预设数量级 < 100，代价可忽略）。
 * - `YuMoBox/watermarks/` —— 图片水印的**素材目录**。创建/导入预设时把选中的图拷贝进来，
 *   预设只存相对文件名；换机时 config/ + watermarks/ 一起拷走即全量恢复。
 * - Room 表 `watermark_presets` —— **运行缓存**，为既有的 Flow 订阅服务；启动时以 JSON
 *   为准整体替换，所有变更先落 JSON 再同步 Room。
 *
 * `.yumowm` 包（本质 zip）是**单预设**的导出/导入格式：内含 `preset.json` + 素材文件，
 * 用于分享与备份；导入时素材进素材目录、预设以新 id 新名称入列表。
 */
class WatermarkStore(private val context: Context) {

    companion object {
        private const val TAG = "WatermarkStore"
        const val PACKAGE_EXTENSION = ".yumowm"
        private const val PRESET_ENTRY = "preset.json"
    }

    private val moshi = Moshi.Builder().build()
    private val listAdapter by lazy {
        moshi.adapter<List<WatermarkPreset>>(
            Types.newParameterizedType(List::class.java, WatermarkPreset::class.java)
        )
    }
    private val presetAdapter by lazy { moshi.adapter<WatermarkPreset>(WatermarkPreset::class.java) }

    private val rootDir by lazy { StoragePathCompat.getYuMoBoxDirectory(context) }
    private val jsonFile by lazy { File(File(rootDir, "config"), "watermark_presets.json") }
    private val assetDir by lazy { File(rootDir, "watermarks").also { it.mkdirs() } }
    private val exportDir by lazy { File(assetDir, "exports").also { it.mkdirs() } }

    // ==================== 主存储（JSON） ==================== //

    /** 读主存储；文件不存在或损坏返回 null（损坏时记日志，不抛出） */
    fun readJson(): List<WatermarkPreset>? {
        if (!jsonFile.exists()) return null
        return try {
            listAdapter.fromJson(jsonFile.readText())?.also { Log.i(TAG, "预设主存储读取成功：${it.size} 条") }
        } catch (e: Exception) {
            Log.e(TAG, "预设主存储解析失败（视为不存在，不覆盖旧数据）：${e.message}")
            null
        }
    }

    /** 全量重写主存储（每次预设变更后调用） */
    fun writeJson(presets: List<WatermarkPreset>): Boolean {
        return try {
            jsonFile.parentFile?.mkdirs()
            jsonFile.writeText(listAdapter.toJson(presets))
            Log.i(TAG, "预设主存储已写入：${presets.size} 条")
            true
        } catch (e: Exception) {
            Log.e(TAG, "预设主存储写入失败：${e.message}")
            false
        }
    }

    // ==================== 素材目录 ==================== //

    /** 把选中的图片拷进素材目录，返回相对文件名；失败返回 null */
    fun importAsset(source: Uri): String? {
        return try {
            val ext = when (context.contentResolver.getType(source)) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> "jpg"
            }
            val filename = "${UUID.randomUUID()}.$ext"
            val target = File(assetDir, filename)
            context.contentResolver.openInputStream(source)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            Log.i(TAG, "素材已导入：$filename (${target.length()} 字节)")
            filename
        } catch (e: Exception) {
            Log.e(TAG, "素材导入失败：$source (${e.message})")
            null
        }
    }

    /**
     * 解析预设的素材文件。兼容两种形态：旧数据存 content:// 引用（直接走 resolver），
     * 新数据存素材目录内的相对文件名。
     */
    fun resolveAsset(preset: WatermarkPreset): android.graphics.Bitmap? {
        val ref = preset.imageFile ?: return null
        return try {
            if (ref.contains("://")) {
                context.contentResolver.openInputStream(Uri.parse(ref))?.use {
                    android.graphics.BitmapFactory.decodeStream(it)
                }
            } else {
                val file = File(assetDir, ref)
                if (file.exists()) android.graphics.BitmapFactory.decodeFile(file.absolutePath) else null
            }
        } catch (e: Exception) {
            Log.e(TAG, "素材加载失败：$ref (${e.message})")
            null
        }
    }

    // ==================== .yumowm 包（zip） ==================== //

    /** 导出单预设为 .yumowm（preset.json + 素材文件），返回包文件 */
    fun exportPreset(preset: WatermarkPreset): File? {
        return try {
            exportDir.mkdirs()
            val safeName = preset.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "preset" }
            val outFile = File(exportDir, "$safeName$PACKAGE_EXTENSION")
            ZipOutputStream(outFile.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(PRESET_ENTRY))
                zip.write(presetAdapter.toJson(preset).toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                val ref = preset.imageFile
                if (ref != null && !ref.contains("://")) {
                    val asset = File(assetDir, ref)
                    if (asset.exists()) {
                        zip.putNextEntry(ZipEntry("asset/${asset.name}"))
                        asset.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    } else {
                        Log.w(TAG, "导出：素材文件缺失 $ref（包内将没有图片）")
                    }
                }
            }
            Log.i(TAG, "导出完成：${outFile.absolutePath}")
            outFile
        } catch (e: Exception) {
            Log.e(TAG, "导出失败：${e.message}")
            null
        }
    }

    /** 从 .yumowm 导入：解析、素材落盘、重名加后缀；返回待入库的预设（id=0 由调用方插入） */
    fun parsePackage(packageUri: Uri): WatermarkPreset? {
        return try {
            val temp = File.createTempFile("import_", PACKAGE_EXTENSION, context.cacheDir)
            context.contentResolver.openInputStream(packageUri)?.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            } ?: return null

            val imported = ZipFile(temp).use { zip ->
                val presetEntry = zip.getEntry(PRESET_ENTRY) ?: throw IllegalStateException("包内缺少 preset.json")
                val presetJson = zip.getInputStream(presetEntry).bufferedReader(Charsets.UTF_8).use {
                    it.readText()
                }
                val preset = presetAdapter.fromJson(presetJson)
                    ?: throw IllegalStateException("preset.json 解析失败")

                // 素材落盘（有 asset/ 条目则用它替换包内记录的引用）
                val assetEntry = zip.entries().toList().firstOrNull { it.name.startsWith("asset/") }
                var result = preset.copy(id = 0)
                if (assetEntry != null) {
                    val ext = assetEntry.name.substringAfterLast('.', "jpg")
                    val filename = "${UUID.randomUUID()}.$ext"
                    zip.getInputStream(assetEntry).use { input ->
                        File(assetDir, filename).outputStream().use { output -> input.copyTo(output) }
                    }
                    result = result.copy(imageFile = filename)
                }
                result
            }
            temp.delete()
            Log.i(TAG, "导入解析成功：${imported.name}")
            imported
        } catch (e: Exception) {
            Log.e(TAG, "导入失败：${e.message}")
            null
        }
    }

    /** 重名检查：返回不与 existing 冲突的名称（冲突则追加序号） */
    fun dedupName(name: String, existing: List<WatermarkPreset>): String {
        if (existing.none { it.name == name }) return name
        var i = 2
        while (existing.any { it.name == "$name ($i)" }) i++
        return "$name ($i)"
    }
}
