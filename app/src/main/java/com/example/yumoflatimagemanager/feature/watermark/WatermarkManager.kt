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
 * 存储分层（ADR 0012）：JSON 主存储（[WatermarkStore]）+ Room 运行缓存。
 * 所有增删改先落 JSON 再同步 Room；启动时 [initialize] 以 JSON 为准对齐缓存，
 * JSON 不存在而缓存有数据（v12 老用户首次升级）则把缓存导出为主存储。
 */
class WatermarkManager(private val context: Context) {

    private val db by lazy { AppDatabase.get(context) }
    private val watermarkDao by lazy { db.watermarkDao() }
    val store by lazy { WatermarkStore(context) }

    /**
     * 启动对齐：主存储与运行缓存二选一为准。
     * - JSON 存在 → 以 JSON 为准替换缓存（换机拷文件场景：缓存被 JSON 覆盖）。
     * - JSON 不存在且缓存有数据（老版本升级）→ 缓存导出为主存储。
     */
    suspend fun initialize() {
        withContext(Dispatchers.IO) {
            val fromJson = store.readJson()
            if (fromJson != null) {
                val cached = watermarkDao.getAllPresetsOnce()
                if (cached != fromJson) {
                    watermarkDao.replaceAllPresets(fromJson)
                    Log.i("WatermarkManager", "运行缓存已按主存储对齐：${fromJson.size} 条")
                }
            } else {
                val cached = watermarkDao.getAllPresetsOnce()
                if (cached.isNotEmpty()) {
                    store.writeJson(cached)
                    Log.i("WatermarkManager", "首次升级：${cached.size} 条预设已从缓存导出为主存储")
                }
            }
        }
    }

    /**
     * 获取所有水印预设的Flow（运行缓存）
     */
    fun getAllPresetsFlow(): Flow<List<WatermarkPreset>> {
        return watermarkDao.getAllPresets()
    }

    /**
     * 插入新的水印预设（图片素材落盘 → 缓存 → 主存储）
     */
    suspend fun insertPreset(preset: WatermarkPreset) {
        withContext(Dispatchers.IO) {
            val ready = materializeImage(preset)
            watermarkDao.insertPreset(ready)
            persistAll()
        }
    }

    /**
     * 更新水印预设
     */
    suspend fun updatePreset(preset: WatermarkPreset) {
        withContext(Dispatchers.IO) {
            val ready = materializeImage(preset)
            watermarkDao.updatePreset(ready)
            persistAll()
        }
    }

    /**
     * 删除水印预设
     */
    suspend fun deletePreset(preset: WatermarkPreset) {
        withContext(Dispatchers.IO) {
            watermarkDao.deletePreset(preset)
            persistAll()
        }
    }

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

    /**
     * 图片素材落盘：preset 携带的还是"刚选的图"引用（content://）时，
     * 拷进素材目录并把 imageFile 换成相对文件名。
     */
    private suspend fun materializeImage(preset: WatermarkPreset): WatermarkPreset {
        val ref = preset.imageFile ?: return preset
        if (!ref.startsWith("content://")) return preset // 已是素材文件名
        val filename = store.importAsset(Uri.parse(ref))
        if (filename != null) return preset.copy(imageFile = filename)
        Log.w("WatermarkManager", "素材拷贝失败，保留原引用：$ref")
        return preset
    }

    /** 全量重写主存储（变更后的统一收口） */
    private suspend fun persistAll() {
        store.writeJson(watermarkDao.getAllPresetsOnce())
    }

    /** 导出单预设为 .yumowm 包 */
    suspend fun exportPreset(preset: WatermarkPreset): File? = withContext(Dispatchers.IO) {
        store.exportPreset(preset)
    }

    /** 从 .yumowm 导入（重名自动加后缀），返回是否成功 */
    suspend fun importPreset(packageUri: Uri): Boolean = withContext(Dispatchers.IO) {
        val parsed = store.parsePackage(packageUri) ?: return@withContext false
        val existing = watermarkDao.getAllPresetsOnce()
        val preset = parsed.copy(name = store.dedupName(parsed.name, existing))
        watermarkDao.insertPreset(preset)
        persistAll()
        true
    }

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
