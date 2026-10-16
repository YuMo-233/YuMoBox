package com.example.yumoflatimagemanager.feature.watermark

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.WatermarkPreset
import com.example.yumoflatimagemanager.data.WatermarkSaveOption
import com.example.yumoflatimagemanager.data.WatermarkState
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.media.WatermarkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * WatermarkManager - 处理水印的业务逻辑。
 *
 * 存储分层（ADR 0013）：`.yumowm` 包即预设（[WatermarkStore]，公开目录）+ Room 运行缓存。
 * 所有增删改**先写包**（数据真身）再同步 Room；启动时 [initialize] 先做旧格式一次性迁移，
 * 再扫描目录整体对齐缓存。
 */
class WatermarkManager(private val context: Context) {

    private val db by lazy { AppDatabase.get(context) }
    private val watermarkDao by lazy { db.watermarkDao() }
    val store by lazy { WatermarkStore(context) }

    /**
     * 启动对齐：旧格式一次性迁移（JSON 主存储 + 散素材 → 包），随后扫描目录替换缓存。
     */
    suspend fun initialize() {
        withContext(Dispatchers.IO) {
            migrateLegacyIfNeeded()
            val scanned = store.listPackageFiles().mapNotNull { store.parsePackageFile(it) }
            val cached = watermarkDao.getAllPresetsOnce()
            if (cached != scanned) {
                watermarkDao.replaceAllPresets(scanned)
                Log.i("WatermarkManager", "运行缓存已按包目录对齐：${scanned.size} 条")
            }
        }
    }

    /**
     * 旧格式（ADR 0012：config/watermark_presets.json + watermarks/ 散素材）→ 包。
     * 迁移成功后清理旧文件；JSON 损坏则不删任何东西（宁可留着，不覆盖旧数据）。
     */
    private suspend fun migrateLegacyIfNeeded() {
        if (!store.isLegacyPresent()) return
        val legacy = store.readLegacyJson()
        if (legacy == null) {
            Log.w("WatermarkManager", "旧主存储损坏，跳过迁移（保留原文件）")
            return
        }
        Log.i("WatermarkManager", "检测到旧格式，开始迁移：${legacy.size} 条")
        for (preset in legacy) {
            val bytes = store.readLegacyAssetBytes(preset.imageFile)
            store.writePackage(preset, bytes)
        }
        store.cleanupLegacy()
        Log.i("WatermarkManager", "迁移完成：${legacy.size} 条预设已转为包")
    }

    /** 获取所有水印预设的Flow（运行缓存） */
    fun getAllPresetsFlow(): Flow<List<WatermarkPreset>> {
        return watermarkDao.getAllPresets()
    }

    /** 图片素材字节归一：content://（编辑中选的图）走 resolver，否则从当前包里读 */
    private fun assetBytesOf(preset: WatermarkPreset, oldName: String?): Pair<ByteArray?, String?> {
        val ref = preset.imageFile ?: return null to null
        if (ref.startsWith("content://")) {
            val (bytes, name) = store.readUriBytes(Uri.parse(ref)) ?: return null to ref
            return bytes to name
        }
        // 已在包里：沿用（按改名前的包读）
        val bytes = if (oldName != null && oldName != preset.name) {
            store.readAssetBytes(preset.copy(name = oldName))
        } else {
            store.readAssetBytes(preset)
        }
        return bytes to ref
    }

    /** 现有全部预设名（用于重名检查；excludeSelf 排除改名前的自己） */
    private suspend fun existingNames(excludeSelf: String? = null): List<String> =
        store.listPackageFiles()
            .mapNotNull { store.parsePackageFile(it)?.name }
            .filter { it != excludeSelf }

    /**
     * 保存水印预设（自动判断是插入还是更新）
     */
    suspend fun savePreset(preset: WatermarkPreset) {
        if (preset.id == 0L) {
            insertPreset(preset)
        } else {
            updatePreset(preset)
        }
    }

    /** 插入：写包（数据真身）→ 缓存登记 */
    suspend fun insertPreset(preset: WatermarkPreset) {
        withContext(Dispatchers.IO) {
            val (bytes, assetName) = assetBytesOf(preset, oldName = null)
            val deduped = preset.copy(
                name = store.dedupName(preset.name, existingNames()),
                imageFile = assetName
            )
            val newId = watermarkDao.insertPreset(deduped)
            if (!store.writePackage(deduped.copy(id = newId), bytes)) {
                Log.w("WatermarkManager", "包写入失败，预设仅存于缓存（重启后丢失）：${deduped.name}")
            }
        }
    }

    /** 更新：写包（改名时清旧文件）→ 缓存更新 */
    suspend fun updatePreset(preset: WatermarkPreset) {
        withContext(Dispatchers.IO) {
            val old = watermarkDao.getPresetById(preset.id)
            val (bytes, assetName) = assetBytesOf(preset, oldName = old?.name)
            val ready = preset.copy(imageFile = assetName ?: preset.imageFile)
            val deduped = ready.copy(
                name = store.dedupName(ready.name, existingNames(excludeSelf = old?.name))
            )
            if (!store.writePackage(deduped, bytes, oldName = old?.name)) {
                Log.w("WatermarkManager", "包写入失败：${deduped.name}")
            }
            watermarkDao.updatePreset(deduped)
        }
    }

    /** 删除：删包 → 缓存删除 */
    suspend fun deletePreset(preset: WatermarkPreset) {
        withContext(Dispatchers.IO) {
            store.deletePackage(preset.name)
            watermarkDao.deletePreset(preset)
        }
    }

    /** 从 .yumowm 导入（拷包入库，重名自动加后缀），返回是否成功 */
    suspend fun importPreset(packageUri: Uri): Boolean = withContext(Dispatchers.IO) {
        val (parsed, assetBytes) = store.parseExternalPackage(packageUri)
            ?: return@withContext false
        val deduped = parsed.copy(
            name = store.dedupName(parsed.name, existingNames()),
            imageFile = parsed.imageFile ?: assetBytes?.let { "image.png" }
        )
        val newId = watermarkDao.insertPreset(deduped)
        if (!store.writePackage(deduped.copy(id = newId), assetBytes)) {
            Log.w("WatermarkManager", "导入的包写入失败，预设仅存于缓存：${deduped.name}")
        }
        true
    }

    /** 分享用：预设的包文件本体（FileProvider 交给系统分享器） */
    fun getPackageFile(preset: WatermarkPreset): File = store.packageFile(preset)

    /**
     * 计算水印锚点位置（偏移已是相对目标图的百分比，不再需要 density）
     */
    fun calculateAnchorPosition(
        imageWidth: Int,
        imageHeight: Int,
        preset: WatermarkPreset
    ): Pair<Float, Float> {
        return WatermarkUtils.calculateAnchorPosition(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            anchor = preset.anchor,
            offsetXPct = preset.offsetXPct,
            offsetYPct = preset.offsetYPct
        )
    }

    /**
     * 批量应用水印到图片
     * @return Result<Pair<成功数量, 新文件URI列表>>
     */
    suspend fun applyWatermarkBatch(
        images: List<ImageItem>,
        state: WatermarkState,
        saveOption: WatermarkSaveOption,
        onProgress: (current: Int, total: Int, fileName: String) -> Unit
    ): Result<Pair<Int, List<String>>> {
        return withContext(Dispatchers.IO) {
            WatermarkUtils.applyWatermarkBatch(
                images = images,
                state = state,
                saveOption = saveOption,
                context = context,
                onProgress = onProgress
            )
        }
    }

    /**
     * 扫描新文件到媒体库
     */
    suspend fun scanNewFiles(fileUris: List<String>) {
        withContext(Dispatchers.IO) {
            try {
                val filePaths = fileUris.mapNotNull { uriString ->
                    try {
                        val uri = Uri.parse(uriString)
                        com.example.yumoflatimagemanager.utils.MediaStoreCompat.getFilePath(context, uri)
                    } catch (e: Exception) {
                        Log.e("WatermarkManager", "Failed to get file path for URI: $uriString", e)
                        null
                    }
                }

                if (filePaths.isNotEmpty()) {
                    android.media.MediaScannerConnection.scanFile(
                        context,
                        filePaths.toTypedArray(),
                        null
                    ) { path, uri ->
                        Log.d("WatermarkManager", "Media scan completed for: $path")
                    }
                }
            } catch (e: Exception) {
                Log.e("WatermarkManager", "Failed to scan new files", e)
            }
        }
    }
}
