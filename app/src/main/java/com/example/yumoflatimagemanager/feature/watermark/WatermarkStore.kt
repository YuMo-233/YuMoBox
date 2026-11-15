package com.example.yumoflatimagemanager.feature.watermark

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.WatermarkPreset
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 水印预设存储（ADR 0013，取代 ADR 0012 的 JSON 主存储方案）。
 *
 * **包即预设**：每个预设从创建起就是一个 `.yumowm` 文件（zip），躺在公开目录
 * `YuMoBox/watermarks/` 下——文件管理器里看到的每个包就是一个可用预设：
 * - `preset.json` —— 预设参数（Moshi codegen）；
 * - `asset/<文件名>` —— 图片水印的素材字节（一体式，不再有散的素材文件）。
 *
 * Room 表 `watermark_presets` 仍是运行缓存（Flow 订阅），启动时扫描目录整体对齐；
 * 所有增删改先写包再同步缓存。导入 = 拷包入库（重名加后缀）；分享 = 把包本体
 * 交给系统分享器（FileProvider）。
 */
class WatermarkStore(private val context: Context) {

    companion object {
        private const val TAG = "WatermarkStore"
        const val PACKAGE_EXTENSION = ".yumowm"
        private const val PRESET_ENTRY = "preset.json"
        private const val ASSET_PREFIX = "asset/"
        private const val LEGACY_JSON = "config/watermark_presets.json"
    }

    private val moshi = Moshi.Builder().build()
    private val listAdapter by lazy {
        moshi.adapter<List<WatermarkPreset>>(
            Types.newParameterizedType(List::class.java, WatermarkPreset::class.java)
        )
    }
    private val presetAdapter by lazy { moshi.adapter<WatermarkPreset>(WatermarkPreset::class.java) }

    private val rootDir by lazy { StoragePathCompat.getYuMoBoxDirectory(context) }
    private val presetDir by lazy { File(rootDir, "watermarks").also { it.mkdirs() } }

    // ==================== 包文件枚举与命名 ====================

    /** 目录里全部 .yumowm 包（按名排序，顺序即启动对齐顺序） */
    fun listPackageFiles(): List<File> =
        presetDir.listFiles { f -> f.isFile && f.name.endsWith(PACKAGE_EXTENSION) }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()

    /** 预设名 → 合法包文件名（非法字符替换；保留末尾点号，如 "TestWM." → "TestWM..yumowm"） */
    fun sanitizeName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "preset" }
        return if (cleaned == "." || cleaned == "..") "_$cleaned" else cleaned
    }

    fun packageFile(preset: WatermarkPreset): File =
        File(presetDir, sanitizeName(preset.name) + PACKAGE_EXTENSION)

    /** 重名检查：返回不与 existing 冲突的名称（冲突则追加序号） */
    fun dedupName(name: String, existing: Collection<String>): String {
        if (existing.none { it == name }) return name
        var i = 2
        while (existing.any { it == "$name ($i)" }) i++
        return "$name ($i)"
    }

    // ==================== 包读写 ====================

    /** 解析单个包；损坏时记日志返回 null（跳过，不拖垮整体扫描） */
    fun parsePackageFile(file: File): WatermarkPreset? {
        return try {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry(PRESET_ENTRY) ?: throw IllegalStateException("缺少 preset.json")
                val json = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                presetAdapter.fromJson(json) ?: throw IllegalStateException("preset.json 解析失败")
            }
        } catch (e: Exception) {
            Log.w(TAG, "包解析失败（跳过）：${file.name} (${e.message})")
            null
        }
    }

    /**
     * 写入预设包（全量重写：preset.json + 素材）。先写临时文件再改名，避免写一半损坏。
     * @param assetBytes 图片素材字节；null = 无素材（文字预设），素材由调用方先读出再传入
     * @param oldName 改名前的预设名，用于写完后清掉旧文件
     */
    fun writePackage(preset: WatermarkPreset, assetBytes: ByteArray?, oldName: String? = null): Boolean {
        return try {
            val target = packageFile(preset)
            val tmp = File(presetDir, target.name + ".tmp")
            ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(PRESET_ENTRY))
                zip.write(presetAdapter.toJson(preset).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                if (assetBytes != null) {
                    val assetName = sanitizeName(preset.imageFile ?: "image.png")
                    zip.putNextEntry(ZipEntry(ASSET_PREFIX + assetName))
                    zip.write(assetBytes)
                    zip.closeEntry()
                }
            }
            if (!tmp.renameTo(target)) {
                target.delete()
                check(tmp.renameTo(target)) { "包重命名失败" }
            }
            if (oldName != null && oldName != preset.name) {
                File(presetDir, sanitizeName(oldName) + PACKAGE_EXTENSION).delete()
            }
            Log.i(TAG, "包已写入：${target.name}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "包写入失败：${preset.name} (${e.message})")
            false
        }
    }

    /** 删除预设包 */
    fun deletePackage(name: String) {
        val f = File(presetDir, sanitizeName(name) + PACKAGE_EXTENSION)
        if (f.delete()) {
            // 删除证据（ADR 0044）：同步只凭这条证据才敢删云端
            com.example.yumoflatimagemanager.data.DeleteJournal.record(
                "watermarks/${f.name}",
                origin = com.example.yumoflatimagemanager.data.Tomb.ORIGIN_LOCAL
            )
            Log.i(TAG, "包已删除：${f.name}")
        } else {
            Log.w(TAG, "包删除失败或不存在：${f.name}")
        }
    }

    // ==================== 素材读取（一体式：从包内取） ====================

    /**
     * 解析预设素材位图。两种形态：编辑中未保存的 content:// 引用走 resolver；
     * 已入库的预设从**它自己的包**里解 asset 条目（优先精确名，退化取首个 asset 条目）。
     */
    fun resolveAsset(preset: WatermarkPreset): Bitmap? {
        val ref = preset.imageFile ?: return null
        return try {
            if (ref.contains("://")) {
                context.contentResolver.openInputStream(Uri.parse(ref))?.use {
                    BitmapFactory.decodeStream(it)
                }
            } else {
                val bytes = readAssetBytes(preset) ?: return null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        } catch (e: Exception) {
            Log.e(TAG, "素材加载失败：${preset.name}/${ref} (${e.message})")
            null
        }
    }

    /** 读预设包内的素材字节；无素材或包缺失返回 null */
    fun readAssetBytes(preset: WatermarkPreset): ByteArray? {
        val file = packageFile(preset)
        if (!file.exists()) return null
        return ZipFile(file).use { zip ->
            val wanted = ASSET_PREFIX + sanitizeName(preset.imageFile ?: "")
            val entry = zip.getEntry(wanted)
                ?: zip.entries().toList().firstOrNull { it.name.startsWith(ASSET_PREFIX) }
                ?: return null
            zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    /** 编辑器选图后、保存前：把 content:// 图读成字节（保存时写进包） */
    fun readUriBytes(uri: Uri): Pair<ByteArray, String>? {
        return try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return null
            val name = queryDisplayName(uri) ?: "image.png"
            bytes to name
        } catch (e: Exception) {
            Log.e(TAG, "选图读取失败：$uri (${e.message})")
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        context.contentResolver.query(
            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    // ==================== 导入（拷包入库） ====================

    /** 从外部 Uri（SAF 选中的 .yumowm）解析：返回 预设(id=0, imageFile=包内素材名) + 素材字节 */
    fun parseExternalPackage(uri: Uri): Pair<WatermarkPreset, ByteArray?>? {
        return try {
            val tmp = File.createTempFile("import_", PACKAGE_EXTENSION, context.cacheDir)
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            val result = ZipFile(tmp).use { zip ->
                val presetEntry = zip.getEntry(PRESET_ENTRY) ?: throw IllegalStateException("包内缺少 preset.json")
                val json = zip.getInputStream(presetEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val preset = presetAdapter.fromJson(json) ?: throw IllegalStateException("preset.json 解析失败")
                val assetEntry = zip.entries().toList().firstOrNull { it.name.startsWith(ASSET_PREFIX) }
                val assetBytes = assetEntry?.let { zip.getInputStream(it).use { s -> s.readBytes() } }
                preset.copy(id = 0, imageFile = assetEntry?.name?.removePrefix(ASSET_PREFIX)) to assetBytes
            }
            tmp.delete()
            Log.i(TAG, "导入解析成功：${result.first.name}")
            result
        } catch (e: Exception) {
            Log.e(TAG, "导入失败：${e.message}")
            null
        }
    }

    // ==================== 旧格式迁移（ADR 0012 → 0013，一次性） ====================

    /** 旧主存储（config/watermark_presets.json）是否存在 */
    fun isLegacyPresent(): Boolean = File(rootDir, LEGACY_JSON).exists()

    /** 读旧 JSON 主存储；不存在或损坏返回 null */
    fun readLegacyJson(): List<WatermarkPreset>? = try {
        val f = File(rootDir, LEGACY_JSON)
        if (!f.exists()) null else listAdapter.fromJson(f.readText())?.also {
            Log.i(TAG, "旧主存储读取成功：${it.size} 条")
        }
    } catch (e: Exception) {
        Log.e(TAG, "旧主存储解析失败：${e.message}")
        null
    }

    /** 读旧散素材文件字节（watermarks/<ref>，仅限不含 :// 的相对文件名） */
    fun readLegacyAssetBytes(ref: String?): ByteArray? {
        if (ref == null || ref.contains("://")) return null
        return try {
            val f = File(presetDir, ref)
            if (f.exists()) f.readBytes() else null
        } catch (e: Exception) {
            null
        }
    }

    /** 迁移收尾：删旧 JSON、散素材文件（非 .yumowm）、exports/ 目录 */
    fun cleanupLegacy() {
        runCatching { File(rootDir, LEGACY_JSON).delete() }
        runCatching { File(presetDir, "exports").deleteRecursively() }
        presetDir.listFiles { f -> f.isFile && !f.name.endsWith(PACKAGE_EXTENSION) }
            ?.forEach { runCatching { it.delete() } }
        Log.i(TAG, "旧格式已清理")
    }
}
