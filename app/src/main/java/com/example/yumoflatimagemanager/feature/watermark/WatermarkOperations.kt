package com.example.yumoflatimagemanager.feature.watermark

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import com.example.yumoflatimagemanager.data.local.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 水印操作辅助类，封装所有水印相关的状态和逻辑。
 * 由 MainViewModel 创建并通过委托方式暴露状态和方法。
 */
class WatermarkOperations(
    private val context: Context,
    private val db: AppDatabase,
    private val scope: CoroutineScope,
    private val selectionManager: com.example.yumoflatimagemanager.ui.SelectionManager,
    private val images: () -> List<com.example.yumoflatimagemanager.data.ImageItem>,
    private val onRefreshMedia: () -> Unit,
    private val showProgressDialog: (Boolean) -> Unit,
    private val setOperationProgress: (Int) -> Unit,
    private val setOperationTotal: (Int) -> Unit,
    private val setOperationFileName: (String) -> Unit
) {
    private val watermarkManager by lazy {
        com.example.yumoflatimagemanager.feature.watermark.WatermarkManager(context)
    }

    // 水印相关状态
    var showWatermarkPresetDialog by mutableStateOf(false)
    var showWatermarkEditor by mutableStateOf(false)
    var showWatermarkPreview by mutableStateOf(false)
    var showWatermarkSaveOption by mutableStateOf(false)
    var watermarkPreviewTrigger by mutableStateOf(0)
    var watermarkPresets by mutableStateOf<List<com.example.yumoflatimagemanager.data.WatermarkPreset>>(emptyList())
        private set
    var editingPreset by mutableStateOf<com.example.yumoflatimagemanager.data.WatermarkPreset?>(null)
        private set
    var currentWatermarkState by mutableStateOf<com.example.yumoflatimagemanager.data.WatermarkState?>(null)
    var imageWatermarkParamsList by mutableStateOf<List<com.example.yumoflatimagemanager.data.ImageWatermarkParams>?>(null)
        private set
    var selectedWatermarkSaveOption by mutableStateOf<com.example.yumoflatimagemanager.data.WatermarkSaveOption?>(null)
        private set

    // 加载水印预设（先对齐主存储：JSON 为准，见 ADR 0012）
    fun loadWatermarkPresets() {
        scope.launch {
            watermarkManager.initialize()
            db.watermarkDao().getAllPresets().collect { presets ->
                watermarkPresets = presets
            }
        }
    }

    // 显示水印预设对话框（从"更多"菜单调用）
    fun showWatermarkDialog() {
        if (selectionManager.selectedImages.isEmpty()) {
            android.widget.Toast.makeText(context, "请先选择图片", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        showWatermarkPresetDialog = true
    }

    // 选择预设后显示预览
    fun selectWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) {
        showWatermarkPresetDialog = false

        // 计算初始位置（偏移为相对目标图的百分比，预览基准 1000×1000，见 ADR 0012）
        val (x, y) = com.example.yumoflatimagemanager.media.WatermarkUtils.calculateAnchorPosition(
            imageWidth = 1000,
            imageHeight = 1000,
            anchor = preset.anchor,
            offsetXPct = preset.offsetXPct,
            offsetYPct = preset.offsetYPct
        )

        currentWatermarkState = com.example.yumoflatimagemanager.data.WatermarkState(
            preset = preset,
            currentX = x / 1000f,
            currentY = y / 1000f
        )

        showWatermarkPreview = true
        watermarkPreviewTrigger++
    }

    // 确认水印位置后选择保存方式
    fun confirmWatermarkPosition(state: com.example.yumoflatimagemanager.data.WatermarkState) {
        currentWatermarkState = state
        showWatermarkPreview = false
        showWatermarkSaveOption = true
    }

    // 确认水印位置后选择保存方式（带参数列表）
    fun confirmWatermarkPositionWithParams(
        paramsList: List<com.example.yumoflatimagemanager.data.ImageWatermarkParams>,
        preset: com.example.yumoflatimagemanager.data.WatermarkPreset
    ) {
        imageWatermarkParamsList = paramsList

        android.util.Log.d("WatermarkOperations", "收到 ${paramsList.size} 个参数")
        paramsList.forEachIndexed { index, params ->
            android.util.Log.d("WatermarkOperations",
                "参数$index: uri=${params.imageUri}, " +
                "x=${params.watermarkX}, y=${params.watermarkY}, " +
                "rotation=${params.watermarkRotation}, scale=${params.watermarkScale}"
            )
        }

        val firstParam = paramsList.firstOrNull()
        if (firstParam != null) {
            currentWatermarkState = com.example.yumoflatimagemanager.data.WatermarkState(
                preset = preset,
                currentX = firstParam.watermarkX,
                currentY = firstParam.watermarkY,
                currentRotation = firstParam.watermarkRotation,
                currentAlpha = firstParam.watermarkAlpha,
                currentScale = firstParam.watermarkScale
            )
        }
        showWatermarkPreview = false
        showWatermarkSaveOption = true
    }

    // 选择保存方式后开始应用
    fun confirmWatermarkSaveOption(option: com.example.yumoflatimagemanager.data.WatermarkSaveOption) {
        selectedWatermarkSaveOption = option
        showWatermarkSaveOption = false
        applyWatermarkToSelected()
    }

    // 应用水印到选中图片
    private fun applyWatermarkToSelected() {
        val paramsList = imageWatermarkParamsList
        val state = currentWatermarkState ?: return
        val option = selectedWatermarkSaveOption ?: return
        // 云图无本地文件，加水印会静默失败：先剔除。
        val images = com.example.yumoflatimagemanager.utils.CloudGuard
            .localOnly(context, selectionManager.selectedImages, "加水印")
        if (images.isEmpty()) return

        showProgressDialog(true)
        setOperationProgress(0)
        setOperationTotal(images.size)
        setOperationFileName("")

        scope.launch(Dispatchers.IO) {
            val result = if (paramsList != null && paramsList.isNotEmpty()) {
                com.example.yumoflatimagemanager.media.WatermarkUtils.applyWatermarkBatchWithParams(
                    imageParams = paramsList,
                    preset = state.preset,
                    saveOption = option,
                    context = context,
                    onProgress = { current, total, fileName ->
                        setOperationProgress(current)
                        setOperationFileName(fileName)
                    }
                )
            } else {
                com.example.yumoflatimagemanager.media.WatermarkUtils.applyWatermarkBatch(
                    images = images,
                    state = state,
                    saveOption = option,
                    context = context,
                    onProgress = { current, total, fileName ->
                        setOperationProgress(current)
                        setOperationFileName(fileName)
                    }
                )
            }

            withContext(Dispatchers.Main) {
                showProgressDialog(false)
                selectionManager.clearSelection()
                selectionManager.toggleSelectionMode()

                result.onSuccess { (successCount, newFiles) ->
                    val message = when (option) {
                        com.example.yumoflatimagemanager.data.WatermarkSaveOption.OVERWRITE ->
                            "成功为 $successCount 张图片添加水印"
                        com.example.yumoflatimagemanager.data.WatermarkSaveOption.CREATE_NEW ->
                            "成功创建 $successCount 张带水印的新图片"
                    }
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()

                    // 刷新媒体库，让新图片能够显示
                    onRefreshMedia()

                    // 如果创建了新文件，需要扫描媒体库
                    if (option == com.example.yumoflatimagemanager.data.WatermarkSaveOption.CREATE_NEW && newFiles.isNotEmpty()) {
                        scanNewFiles(newFiles)
                    }
                }

                currentWatermarkState = null
                selectedWatermarkSaveOption = null
            }
        }
    }

    // 扫描新文件到媒体库
    private fun scanNewFiles(fileUris: List<String>) {
        scope.launch(Dispatchers.IO) {
            try {
                val filePaths = fileUris.mapNotNull { uriString ->
                    try {
                        val uri = android.net.Uri.parse(uriString)
                        com.example.yumoflatimagemanager.utils.MediaStoreCompat.getFilePath(context, uri)
                    } catch (e: Exception) {
                        android.util.Log.e("WatermarkOperations", "Failed to get file path for URI: $uriString", e)
                        null
                    }
                }

                if (filePaths.isNotEmpty()) {
                    android.media.MediaScannerConnection.scanFile(
                        context,
                        filePaths.toTypedArray(),
                        null
                    ) { path, uri ->
                        android.util.Log.d("WatermarkOperations", "Media scan completed for: $path")
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("WatermarkOperations", "Failed to scan new files", e)
            }
        }
    }

    // 创建新预设
    fun createWatermarkPreset() {
        editingPreset = null
        showWatermarkEditor = true
    }

    // 编辑预设
    fun editWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) {
        editingPreset = preset
        showWatermarkPresetDialog = false
        showWatermarkEditor = true
    }

    // 保存预设（素材落盘 + 主存储落盘，见 ADR 0012）
    fun saveWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) {
        scope.launch(Dispatchers.IO) {
            watermarkManager.savePreset(preset)
        }
        showWatermarkEditor = false
        showWatermarkPresetDialog = true
    }

    // 删除预设
    fun deleteWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) {
        scope.launch(Dispatchers.IO) {
            watermarkManager.deletePreset(preset)
        }
    }

    // 分享预设包（包即预设：把 .yumowm 本体交给系统分享器，见 ADR 0013）
    fun shareWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) {
        val file = watermarkManager.getPackageFile(preset)
        if (!file.exists()) {
            android.widget.Toast.makeText(context, "包不存在：${file.name}", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            )
        }
        try {
            // chooser 是新建的 intent，NEW_TASK 标志必须加在它身上（外层 context 非 Activity）
            val chooser = android.content.Intent.createChooser(intent, "分享水印包").apply {
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            android.util.Log.w("WatermarkShare", "分享失败：${e.javaClass.simpleName}: ${e.message}")
            android.widget.Toast.makeText(context, "没有可用的分享目标", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // 从 .yumowm 包导入预设
    fun importWatermarkPreset(uri: android.net.Uri) {
        scope.launch(Dispatchers.IO) {
            val ok = watermarkManager.importPreset(uri)
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(
                    context,
                    if (ok) "导入成功" else "导入失败（不是有效的水印包）",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // 关闭对话框
    fun dismissWatermarkDialogs() {
        showWatermarkPresetDialog = false
        showWatermarkEditor = false
        showWatermarkPreview = false
        showWatermarkSaveOption = false
    }
}
