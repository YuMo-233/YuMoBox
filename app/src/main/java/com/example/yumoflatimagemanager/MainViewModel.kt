package com.example.yumoflatimagemanager

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.activity.result.ActivityResultLauncher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ConfigMigration
import com.example.yumoflatimagemanager.data.PrefKeys
import com.example.yumoflatimagemanager.data.TagConfig
import com.example.yumoflatimagemanager.data.AlbumConfig
import com.example.yumoflatimagemanager.data.ScrollPosition
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.media.FileRenameManager
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import com.example.yumoflatimagemanager.ui.screens.Screen
import com.example.yumoflatimagemanager.ui.AlbumManagerImpl
import com.example.yumoflatimagemanager.ui.SelectionManagerImpl
import com.example.yumoflatimagemanager.ui.ScreenManagerImpl
import com.example.yumoflatimagemanager.ui.UiStateManagerImpl
import com.example.yumoflatimagemanager.ui.RefreshManager
import com.example.yumoflatimagemanager.ui.RefreshManagerImpl
import com.example.yumoflatimagemanager.ui.createRefreshManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.utils.naturalCompare
import com.example.yumoflatimagemanager.utils.VideoIdentityUtils
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl
import com.example.yumoflatimagemanager.domain.usecase.ObserveTagsUseCase
import com.example.yumoflatimagemanager.sync.OneDriveSyncWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.drop
import com.example.yumoflatimagemanager.media.TimeMetadataUpdater
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.local.MediaTagCrossRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import android.util.Log
import android.net.Uri
import androidx.core.content.FileProvider
import android.widget.Toast
import java.io.File


/**
 * MainViewModel 用于管理应用的主要状态和逻辑
 */
class MainViewModel(private val context: Context, isColdStart: Boolean = false) : ViewModel() {
    // 权限启动器
    lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>
    
    // 媒体内容管理器
    val mediaContentManager = MediaContentManager(context)
    
    // 相册管理器
    private val albumManager = AlbumManagerImpl()
    
    // 选择管理器
    val selectionManager = SelectionManagerImpl()
    
    // 屏幕管理器
    private val screenManager = ScreenManagerImpl()
    
    // UI状态管理器
    private val uiStateManager = UiStateManagerImpl()
    
    // 配置管理器 - 替换原有的 preferencesManager
    // ConfigManager 是一个单例对象，直接使用即可
    
    // ============ 新架构：标签功能代理 ============
    // 使用新的 TagViewModel 来管理所有标签功能
    // 注意：使用 lazy 初始化以避免循环依赖，但确保在需要时已初始化
    private val _tagViewModel by lazy { 
        com.example.yumoflatimagemanager.feature.tag.TagViewModelNew(context, mediaContentManager)
    }
    
    // 公开的标签视图模型，供UI组件使用
    val tagViewModel get() = _tagViewModel
    
    // 安全模式管理器
    private val secureModeManager = SecureModeManager
    
    // 刷新管理器
    private val refreshManager: RefreshManager = createRefreshManager(selectionManager, screenManager)

    // ============ 标签代理（委托给 TagViewModelNew） ============
    private val db by lazy { AppDatabase.get(context) }
    private val tagRepo by lazy { FileTagRepositoryImpl(db.tagDao(), context) }
    val tagsFlow: Flow<List<com.example.yumoflatimagemanager.data.local.TagWithChildren>> =
        ObserveTagsUseCase(tagRepo).invoke()

    // 主题配置
    var selectedThemePresetId by mutableStateOf(ConfigManager.readThemeConfig().selectedPresetId)
        private set
    
    fun changeThemePreset(presetId: String) {
        selectedThemePresetId = presetId
        val config = ConfigManager.readThemeConfig()
        config.selectedPresetId = presetId
        ConfigManager.writeThemeConfig(config)
    }
    
    val availableThemePresets = com.example.yumoflatimagemanager.data.ThemePresets.allPresets
    
    // 媒体操作状态管理器（管理删除/移动/复制/水印的 UI 状态）
    val mediaOpState = com.example.yumoflatimagemanager.ui.MediaOperationStateManager()
    // 以下为兼容委托属性（保持对外接口不变，新代码请直接使用 mediaOpState）
    var showAlbumSelectionScreen
        get() = mediaOpState.showAlbumSelectionScreen
        set(v) { mediaOpState.showAlbumSelectionScreen = v }
    // 相册选择屏幕的退出动画类型（使用 MainViewModel 原有枚举）
    var albumSelectionExitAnimation by mutableStateOf(AlbumSelectionExitAnimation.SLIDE_OUT)
        private set
    var showMoveCopyDialog
        get() = mediaOpState.showMoveCopyDialog
        set(v) { mediaOpState.showMoveCopyDialog = v }
    var selectedTargetAlbum
        get() = mediaOpState.selectedTargetAlbum
        set(v) { mediaOpState.selectedTargetAlbum = v }
    var showOperationProgressDialog
        get() = mediaOpState.showProgressDialog
        set(v) { mediaOpState.showProgressDialog = v }
    var operationProgress
        get() = mediaOpState.operationProgress
        set(v) { mediaOpState.operationProgress = v }
    var operationTotal
        get() = mediaOpState.operationTotal
        set(v) { mediaOpState.operationTotal = v }
    var currentOperationFileName
        get() = mediaOpState.currentOperationFileName
        set(v) { mediaOpState.currentOperationFileName = v }

    // 删除确认对话框
    var showDeleteConfirmDialog
        get() = mediaOpState.showDeleteConfirmDialog
        set(v) { mediaOpState.showDeleteConfirmDialog = v }

    // 私有相册确认对话框
    var showPrivateAlbumConfirmDialog by mutableStateOf(false)
        private set
    private var _privateAlbumConfirmAlbumsInfo by mutableStateOf<List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo>>(emptyList())
    val privateAlbumConfirmAlbumsInfo: List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo> get() = _privateAlbumConfirmAlbumsInfo
    private var _privateAlbumConfirmAction by mutableStateOf<(() -> Unit)?>(null)
    val privateAlbumConfirmAction: (() -> Unit)? get() = _privateAlbumConfirmAction

    // ==================== 水印功能（委托到 watermarkOps） ====================
    private val watermarkOps = com.example.yumoflatimagemanager.WatermarkOperations(
        context = context,
        db = db,
        scope = viewModelScope,
        selectionManager = selectionManager,
        images = { images },
        onRefreshMedia = { refreshMedia() },
        showProgressDialog = { showOperationProgressDialog = it },
        setOperationProgress = { operationProgress = it },
        setOperationTotal = { operationTotal = it },
        setOperationFileName = { currentOperationFileName = it }
    )
    
    var showWatermarkPresetDialog: Boolean
        get() = watermarkOps.showWatermarkPresetDialog
        set(v) { watermarkOps.showWatermarkPresetDialog = v }
    var showWatermarkEditor: Boolean
        get() = watermarkOps.showWatermarkEditor
        set(v) { watermarkOps.showWatermarkEditor = v }
    var showWatermarkPreview: Boolean
        get() = watermarkOps.showWatermarkPreview
        set(v) { watermarkOps.showWatermarkPreview = v }
    var showWatermarkSaveOption: Boolean
        get() = watermarkOps.showWatermarkSaveOption
        set(v) { watermarkOps.showWatermarkSaveOption = v }
    var watermarkPreviewTrigger: Int
        get() = watermarkOps.watermarkPreviewTrigger
        set(v) { watermarkOps.watermarkPreviewTrigger = v }
    val watermarkPresets: List<com.example.yumoflatimagemanager.data.WatermarkPreset>
        get() = watermarkOps.watermarkPresets
    val editingPreset: com.example.yumoflatimagemanager.data.WatermarkPreset?
        get() = watermarkOps.editingPreset
    var currentWatermarkState: com.example.yumoflatimagemanager.data.WatermarkState?
        get() = watermarkOps.currentWatermarkState
        set(v) { watermarkOps.currentWatermarkState = v }
    val imageWatermarkParamsList: List<com.example.yumoflatimagemanager.data.ImageWatermarkParams>?
        get() = watermarkOps.imageWatermarkParamsList
    val selectedWatermarkSaveOption: com.example.yumoflatimagemanager.data.WatermarkSaveOption?
        get() = watermarkOps.selectedWatermarkSaveOption
    
    var deleteConfirmMessage
        get() = mediaOpState.deleteConfirmMessage
        set(v) { mediaOpState.deleteConfirmMessage = v }

    
    
    private var currentOperationJob: kotlinx.coroutines.Job? = null
    /** 原子锁，防止移动/复制操作重复点击 */
    private val operationInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    /** 待执行的移动/复制操作队列（连续操作逐个执行） */
    private val operationQueue = java.util.ArrayDeque<() -> Unit>()

    private fun enqueueOperation(op: () -> Unit) {
        operationQueue.addLast(op)
        processNextOperation()
    }

    private fun processNextOperation() {
        if (operationInProgress.get()) return
        val next = operationQueue.pollFirst() ?: return
        if (!operationInProgress.compareAndSet(false, true)) {
            operationQueue.addFirst(next)
            return
        }
        next()
    }

    // 标签展开状态与滚动位置持久化key
    private val PREF_ACTIVE_TAGS = PrefKeys.ACTIVE_TAGS
    private val PREF_EXCLUDED_TAGS = PrefKeys.EXCLUDED_TAGS
    private val PREF_EXPANDED_TAGS = PrefKeys.EXPANDED_TAGS
    private val PREF_EXPANDED_REFERENCED_TAGS = PrefKeys.EXPANDED_REFERENCED_TAGS
    private val PREF_TAG_DRAWER_SCROLL_INDEX = PrefKeys.TAG_DRAWER_SCROLL_INDEX
    private val PREF_GRID_SCROLL_INDEX = PrefKeys.GRID_SCROLL_INDEX
    private val PREF_GRID_SCROLL_OFFSET = PrefKeys.GRID_SCROLL_OFFSET

    // 过滤结果 StateFlow - 非阻塞式响应式数据流
    private val _filteredImagesFlow = MutableStateFlow<List<ImageItem>>(emptyList())
    val filteredImagesFlow: StateFlow<List<ImageItem>> = _filteredImagesFlow
    
    // 过滤状态：是否正在过滤
    private val _isFiltering = MutableStateFlow(false)
    val isFiltering: StateFlow<Boolean> = _isFiltering
    
    // 过滤缓存键，避免重复计算
    private var lastFilterState: String = ""
    
    // 兼容性：保留旧的 getter 用于向后兼容，但现在它只是返回 Flow 的当前值
    @Deprecated("Use filteredImagesFlow.collectAsState() instead", ReplaceWith("filteredImagesFlow.value"))
    val filteredImages: List<ImageItem>
        get() = _filteredImagesFlow.value

    // 添加标签到选中图片（委托）
    fun addTagToSelected(tagId: Long) {
        if (selectedImages.isEmpty()) return
        _tagViewModel.addTagToSelectedImages(selectedImages, tagId)
    }

    fun removeTagFromSelected(tagId: Long) {
        if (selectedImages.isEmpty()) return
        _tagViewModel.removeTagFromSelectedImages(selectedImages, tagId)
    }
    
    // 批量添加标签到媒体（分批处理）
    // 批量移除标签（分批处理）
    
    /**
     * 根据标签组ID获取标签列表
     * @param tagGroupId 标签组ID
     * @param allTags 所有标签列表
     * @return 该标签组下的标签列表
     */
    suspend fun getTagsByTagGroupId(tagGroupId: Long, allTags: List<com.example.yumoflatimagemanager.data.local.TagWithChildren>): List<com.example.yumoflatimagemanager.data.local.TagWithChildren> {
        return try {
            if (tagGroupId == 1L) {
                // 未分组标签组的特殊处理：显示所有不在任何标签组中的标签
                
                // 获取所有标签组
                val allTagGroups = tagViewModel.tagGroupsFlow.first()
                
                // 获取所有标签组的标签ID集合
                val allTagsInAnyGroup = mutableSetOf<Long>()
                for (tagGroup in allTagGroups) {
                    if (tagGroup.id != 1L) { // 排除未分组自身
                        val tagIdsInGroup = tagViewModel.getTagsByTagGroupId(tagGroup.id).map { it.id }
                        allTagsInAnyGroup.addAll(tagIdsInGroup)
                    }
                }
                
                // 找出所有标签中不在任何标签组中的标签
                allTags.filter { !allTagsInAnyGroup.contains(it.tag.id) }
            } else {
                // 普通标签组：显示该组下的标签
                val tagIdsInGroup = tagViewModel.getTagsByTagGroupId(tagGroupId).map { it.id }.toSet()
                allTags.filter { tagIdsInGroup.contains(it.tag.id) }
            }
        } catch (e: Exception) {
            Log.e("MainViewModel", "获取标签组下的标签失败: $tagGroupId", e)
            allTags // 发生错误时返回所有标签
        }
    }

    // 过滤：切换标签（委托给 TagViewModelNew + 保留被动迁移）
    fun toggleTagFilter(tagId: Long) {
        // 先委托给 TagViewModelNew 处理状态更新
        _tagViewModel.toggleTagFilter(tagId)
        clearFilterCache()

        // === 被动迁移触发器 ===
        // 当启用标签过滤时，检查是否需要迁移
        if (_tagViewModel.activeTagFilterIds.contains(tagId)) {
            triggerPassiveMigration(tagId)
        }
    }
    
    /**
     * 删除图片时归档哈希到标签回收站（tags_recycle）
     *
     * 标签回收站时间窗口方案：删除图片（物理删除）后，把该图片的内容哈希按所属标签
     * 写入档案；TTL 内图片复活（重新导入/复制品存活/云同步恢复）则标签关联保留，
     * 超时由惰性回收检查确认图片不存在后自动解绑。TTL 设为 0 时跳过档案、立即解绑。
     */
    private suspend fun cacheDeletedImages(imagesToDelete: List<com.example.yumoflatimagemanager.data.ImageItem>) {
        // 当前生效的失效时间（毫秒）：debug 分钟档优先于天档，0 表示立即解绑
        val ttlMillis = com.example.yumoflatimagemanager.data.model.TagRecycleManager.currentTtlMillis()
        val tagFileManager = com.example.yumoflatimagemanager.data.model.TagFileManager

        // 一次性取出所有标签（原实现每张图片都取一次）；没有任何标签时直接结束：
        // 没有标签就不存在"标签关联"，无需为任何图片计算哈希。
        val allTags = tagFileManager.getAllTags()
        if (allTags.isEmpty()) {
            Log.d("MainViewModel", "没有任何标签，跳过删除建档（不计算哈希）")
            return
        }

        for (image in imagesToDelete) {
            try {
                // 预筛：只有"地址命中"的图片才可能属于某个标签——地址簿是内存数据、比对零成本，
                // 而计算哈希需要整图解码（昂贵）。原实现对所有图片无条件解码，无标签图片纯属白干。
                // 取舍：换机后地址失效的图片会被此处跳过、因而不建档，结果是标签里残留一个
                // 不可达身份（不丢标签关联本身）；该类残留由"媒体地址校准"统一负责。见 ADR 0005。
                val uriString = image.uri.toString()
                // 三种地址形态都要看：hashToPathMap（媒体ID槽）、hashToFilePathMap（文件路径槽，安全模式等）、
                // mediaPaths（旧形态，视频等仍只在这里）。与取址方法保持一致。
                @Suppress("DEPRECATION", "kotlin:S1874")
                val hasRelatedTag = allTags.any { tagData ->
                    tagData.hashToPathMap.values.any { it == uriString } ||
                        tagData.hashToFilePathMap.values.any { it == uriString } ||
                        tagData.mediaPaths.any { it == uriString }
                }
                if (!hasRelatedTag) {
                    Log.d("MainViewModel", "地址未命中任何标签，跳过删除建档：$uriString")
                    continue
                }

                // 图片走 SHA-256 像素哈希；视频算不出像素哈希，改用"封面帧 dHash"作为内容身份（见 ADR 0006）
                val hash = com.example.yumoflatimagemanager.utils.VideoIdentityUtils
                    .identityOf(context, image.uri, image.isVideo, image.size)
                    ?: continue
                
                if (ttlMillis <= 0) {
                    // TTL=0：删除后立即解绑，跳过档案直接按哈希从所有标签移除
                    tagRepo.removeHashFromAllTags(hash)
                } else {
                    // 归档：按该图当前所属标签写入回收站档案（每标签一份）
                    val matchedTags = allTags.filter { it.imageHashes.contains(hash) }
                    for (tagData in matchedTags) {
                        com.example.yumoflatimagemanager.data.model.TagRecycleManager.addEntry(
                            tagId = tagData.id,
                            hash = hash,
                            mediaPath = image.uri.toString(),
                            fileSize = image.size
                        )
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 触发被动迁移
     * 当用户访问（启用过滤）标签时，检查并迁移旧数据
     */
    private fun triggerPassiveMigration(tagId: Long) {
        Log.d("MainViewModel", "=== 开始触发被动迁移 tagId=$tagId ===")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 1. 获取标签数据
                val tagData = com.example.yumoflatimagemanager.data.model.TagFileManager.readTag(tagId)
                    ?: run {
                        Log.e("MainViewModel", "读取标签失败：tagId=$tagId, 文件不存在")
                        return@launch
                    }
                
                Log.d("MainViewModel", "读取标签成功：tagId=$tagId, name=${tagData.name}, mediaPaths 大小=${tagData.mediaPaths.size}, imageHashes 大小=${tagData.imageHashes.size}, needsMigration=${tagData.needsMigration}")
                
                // 2. 检查是否需要迁移
                val needsMigration = tagData.checkNeedsMigration()
                Log.d("MainViewModel", "checkNeedsMigration 结果=$needsMigration")
                
                if (!needsMigration) {
                    Log.d("MainViewModel", "标签不需要迁移：tagId=$tagId")
                    return@launch
                }
                
                Log.d("MainViewModel", "触发被动迁移：tagId=$tagId, name=${tagData.name}")
                
                // 3. 执行迁移（不阻塞 UI）
                Log.d("MainViewModel", "开始调用 migrateTagFromPathsToHashes...")
                val result = com.example.yumoflatimagemanager.data.model.TagDataMigration.migrateTagFromPathsToHashes(context, tagId)
                
                Log.d("MainViewModel", "迁移返回：success=${result.success}, message=${result.message}, migratedCount=${result.migratedCount}")
                
                withContext(Dispatchers.Main) {
                    if (result.success) {
                        Log.d("MainViewModel", "被动迁移成功：tagId=$tagId")
                    } else {
                        Log.w("MainViewModel", "被动迁移失败：tagId=$tagId, message=${result.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "被动迁移异常：tagId=$tagId", e)
            }
        }
    }
    
    // 切换标签排除模式（委托）
    fun toggleTagExclusion(tagId: Long) {
        _tagViewModel.toggleTagExclusion(tagId)
        clearFilterCache()
    }
    
    // 清理过滤缓存并触发重新过滤
    private fun clearFilterCache() {
        lastFilterState = ""
        // 异步触发过滤更新
        triggerFilterUpdate()
    }
    
    /**
     * 异步触发过滤更新 - 在后台线程执行，不阻塞主线程
     */
    private fun triggerFilterUpdate() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val current = images
                val filters = _tagViewModel.activeTagFilterIds
                val excludes = _tagViewModel.excludedTagIds
                val hasActiveFilter = filters.isNotEmpty() || excludes.isNotEmpty()

                // 安全模式开启时，标签筛选范围并入私密图（解锁状态下筛标签应能筛到私密内容，
                // 否则"安全模式关闭时筛得到、打开后筛不到"）。未过滤的普通视图不受影响。
                val secureMode = if (hasActiveFilter) {
                    runCatching { secureModeManager.isSecureModeEnabled(context) }.getOrDefault(false)
                } else false

                // 构建当前过滤状态键（含安全模式状态：切换后缓存必须失效重算）
                val currentFilterState = "${filters.sorted()}_${excludes.sorted()}_${current.size}_$secureMode"
                
                // 如果状态未变化且已有缓存，直接返回
                if (currentFilterState == lastFilterState && _filteredImagesFlow.value.isNotEmpty()) {
                    return@launch
                }
                
                // 标记正在过滤
                _isFiltering.value = true
                
                // 如果没有激活的过滤和排除，返回全部图片
                val result = if (!hasActiveFilter) {
                    current
                } else {
                    // 基础列表并入私密图（仅安全模式开启且有过滤时）
                    val base = if (secureMode) {
                        val existingUris = current.mapTo(HashSet(current.size * 2)) { it.uri.toString() }
                        current + mediaContentManager.allPrivateImages.filter { it.uri.toString() !in existingUris }
                    } else {
                        current
                    }

                    // 地址校准（大小找候选 → 多候选哈希确认 → 回填地址槽）挂在过滤流程上：
                    // 安全模式切换/换机后地址变化，这里顺带回填文件路径槽等新地址；内置 5 分钟节流。
                    runCatching {
                        com.example.yumoflatimagemanager.feature.tag.manager.TagAddressReconciler.reconcileIfDue(
                            context = context,
                            media = mediaContentManager.allImages + mediaContentManager.allVideos +
                                mediaContentManager.allPrivateImages
                        )
                    }.onFailure { Log.w("MainViewModel", "地址校准失败（筛选继续，用现有地址）", it) }

                    // 执行过滤计算
                    computeFilteredImages(base, filters, excludes)
                }

                // 诊断日志：筛选输出条数（便于排查"标签筛不出图/筛出不该有的图"）
                if (filters.isNotEmpty() || excludes.isNotEmpty()) {
                    Log.d("MainViewModel", "标签筛选结束：输入 ${current.size} 条 → 输出 ${result.size} 条（筛选=$filters 排除=$excludes）")
                }

                // 更新过滤结果
                withContext(Dispatchers.Main) {
                    _filteredImagesFlow.value = result
                    // 过滤后确保选中项始终可见，除非手动取消
                    if (selectionManager.isSelectionMode) {
                        val selectedIds = selectionManager.selectedImages.map { it.id }.toHashSet()
                        if (selectedIds.isNotEmpty()) {
                            val missingSelected = selectionManager.selectedImages.filter { sel ->
                                result.none { r -> r.id == sel.id }
                            }
                            if (missingSelected.isNotEmpty()) {
                                _filteredImagesFlow.value = result + missingSelected
                            }
                        }
                    }
                    lastFilterState = currentFilterState
                    _isFiltering.value = false
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "过滤失败: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    _isFiltering.value = false
                    // 发生错误时，至少保持当前图片列表可访问
                    if (_filteredImagesFlow.value.isEmpty()) {
                        _filteredImagesFlow.value = images
                    }
                }
            }
        }
    }
    
    /**
     * 计算过滤后的图片列表（避免主线程阻塞）
     */
    private suspend fun computeFilteredImages(
        current: List<ImageItem>,
        filters: Set<Long>,
        excludes: Set<Long>
    ): List<ImageItem> {
        var result = current
        val startMs = System.currentTimeMillis()

        // 地址 → 期望大小：地址命中后要复核大小，挡住"地址被复用/易主"造成的误配（见 ADR 0006）
        val addressToSize: Map<String, Long> =
            if (filters.isNotEmpty() || excludes.isNotEmpty()) buildAddressToSizeMap() else emptyMap()

        // 本轮筛选共享的标签快照与统计（避免逐项重复扫标签目录，并支撑预筛诊断日志）
        val allTags = TagFileManager.getAllTags()
        val stats = FilterStats()

        // 诊断日志：筛选输入/输出条数（便于排查"标签筛不出图"类问题）
        if (filters.isNotEmpty() || excludes.isNotEmpty()) {
            Log.d("MainViewModel", "标签筛选开始：输入 ${current.size} 条，筛选=$filters 排除=$excludes")
        }

        // 处理标签过滤逻辑
        if (filters.isNotEmpty() || excludes.isNotEmpty()) {
            // 情况1：只有激活过滤（正常交集过滤）
            if (filters.isNotEmpty() && excludes.isEmpty()) {
                // 未分类过滤：显示未被任何标签打上的图片
                if (filters.contains(-1L) && filters.size == 1) {
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    val taggedPathSet = taggedPaths.toHashSet()
                    val gate = buildSizeGate(allTags.map { it.id }.toSet(), allTags)
                    result = result.filter { !isUriInTagSet(it, taggedPathSet, addressToSize, allTags, gate, stats) }
                } else {
                    // 对每个选中标签，取 该标签 ∪ 所有子孙（含引用） 的媒体路径集合
                    val effectiveTagIdsPerFilter: List<Set<Long>> = filters
                        .filter { it != -1L }
                        .map { tagId ->
                            val descendants = tagRepo.getDescendantTagIds(tagId)
                            (descendants + tagId).toSet()
                        }

                    if (effectiveTagIdsPerFilter.isNotEmpty()) {
                        var intersection: Set<String>? = null
                        for (tagIdSet in effectiveTagIdsPerFilter) {
                            val paths = tagRepo.getMediaPathsByAnyTag(tagIdSet.toList())
                            val pathSet = paths.toHashSet()
                            intersection = if (intersection == null) pathSet else intersection!!.intersect(pathSet)
                            if (intersection!!.isEmpty()) break
                        }

                        val finalSet = intersection ?: emptySet()
                        val gates = effectiveTagIdsPerFilter.map { buildSizeGate(it, allTags) }
                        result = result.filter { matchesTagPath(it, finalSet, effectiveTagIdsPerFilter, addressToSize, allTags, gates, stats) }
                    }
                }
            }
            // 情况2：只有排除过滤（所有选中标签都是排除模式）
            else if (filters.isEmpty() && excludes.isNotEmpty()) {
                val excludedPaths = mutableSetOf<String>()
                val involvedTagIds = mutableSetOf<Long>()
                var unclassifiedOnly = false

                for (excludeTagId in excludes) {
                    if (excludeTagId == -1L) {
                        // 排除未分类 = 只保留有标签的图片
                        unclassifiedOnly = true
                        continue
                    }
                    val descendants = tagRepo.getDescendantTagIds(excludeTagId)
                    val allExcludeTagIds = (descendants + excludeTagId).toSet()
                    val paths = tagRepo.getMediaPathsByAnyTag(allExcludeTagIds.toList())
                    excludedPaths.addAll(paths)
                    involvedTagIds.addAll(allExcludeTagIds)
                }

                if (unclassifiedOnly) {
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    val taggedPathSet = taggedPaths.toHashSet()
                    val gate = buildSizeGate(allTags.map { it.id }.toSet(), allTags)
                    result = result.filter { isUriInTagSet(it, taggedPathSet, addressToSize, allTags, gate, stats) }
                }
                if (involvedTagIds.isNotEmpty()) {
                    val gate = buildSizeGate(involvedTagIds, allTags)
                    result = result.filter { !isUriInTagSet(it, excludedPaths, addressToSize, allTags, gate, stats) }
                }
            }
            // 情况3：同时有激活过滤和排除过滤
            else if (filters.isNotEmpty() && excludes.isNotEmpty()) {
                // 先处理激活过滤
                if (filters.contains(-1L) && filters.size == 1) {
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    val taggedPathSet = taggedPaths.toHashSet()
                    val gate = buildSizeGate(allTags.map { it.id }.toSet(), allTags)
                    result = result.filter { !isUriInTagSet(it, taggedPathSet, addressToSize, allTags, gate, stats) }
                } else {
                    val effectiveTagIdsPerFilter: List<Set<Long>> = filters
                        .filter { it != -1L }
                        .map { tagId ->
                            val descendants = tagRepo.getDescendantTagIds(tagId)
                            (descendants + tagId).toSet()
                        }

                    if (effectiveTagIdsPerFilter.isNotEmpty()) {
                        var intersection: Set<String>? = null
                        for (tagIdSet in effectiveTagIdsPerFilter) {
                            val paths = tagRepo.getMediaPathsByAnyTag(tagIdSet.toList())
                            val pathSet = paths.toHashSet()
                            intersection = if (intersection == null) pathSet else intersection!!.intersect(pathSet)
                            if (intersection!!.isEmpty()) break
                        }

                        val finalSet = intersection ?: emptySet()
                        val gates = effectiveTagIdsPerFilter.map { buildSizeGate(it, allTags) }
                        result = result.filter { matchesTagPath(it, finalSet, effectiveTagIdsPerFilter, addressToSize, allTags, gates, stats) }
                    }
                }

                // 再处理排除模式
                val excludedPaths = mutableSetOf<String>()
                val involvedTagIds = mutableSetOf<Long>()
                var unclassifiedOnly = false
                for (excludeTagId in excludes) {
                    if (excludeTagId == -1L) {
                        // 排除未分类 = 只保留有标签的图片（在已过滤结果上再过滤）
                        unclassifiedOnly = true
                        continue
                    }
                    val descendants = tagRepo.getDescendantTagIds(excludeTagId)
                    val allExcludeTagIds = (descendants + excludeTagId).toSet()
                    val paths = tagRepo.getMediaPathsByAnyTag(allExcludeTagIds.toList())
                    excludedPaths.addAll(paths)
                    involvedTagIds.addAll(allExcludeTagIds)
                }
                if (unclassifiedOnly) {
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    val taggedPathSet = taggedPaths.toHashSet()
                    val gate = buildSizeGate(allTags.map { it.id }.toSet(), allTags)
                    result = result.filter { isUriInTagSet(it, taggedPathSet, addressToSize, allTags, gate, stats) }
                }
                if (involvedTagIds.isNotEmpty()) {
                    val gate = buildSizeGate(involvedTagIds, allTags)
                    result = result.filter { !isUriInTagSet(it, excludedPaths, addressToSize, allTags, gate, stats) }
                }
            }
        }

        // 诊断日志：预筛跳过与身份计算明细（含耗时），便于一眼判断慢在哪个环节
        if (filters.isNotEmpty() || excludes.isNotEmpty()) {
            Log.d("MainViewModel", "标签筛选明细：预筛跳过 ${stats.prefilterSkipped} 条，身份计算 ${stats.identityComputed} 条，内存不足跳过 ${stats.oomSkipped} 条，耗时 ${System.currentTimeMillis() - startMs}ms")
        }

        return result
    }

    /**
     * 地址命中后的复核（置信度阶梯的第二级）：大小一致 → 通过；大小不符 → 不采信该地址，交由身份定夺
     * （可能是地址易主，也可能是原件被改写，如"修改时间"重写 EXIF）；地址未记录大小（老数据）→ 保守通过。
     * 返回 null 表示"地址未命中"，交给身份找回。
     */
    private fun addressHitVerdict(
        image: ImageItem,
        uriSet: Set<String>,
        addressToSize: Map<String, Long>
    ): Boolean? {
        val uriString = image.uri.toString()
        // 地址形态归一：file:// 前缀与裸路径视为同一地址（不改变匹配结果，省掉因形态差异白跑的身份计算）
        val plainPath = uriString.removePrefix("file://")
        val hitKey = when {
            uriSet.contains(uriString) -> uriString
            plainPath != uriString && uriSet.contains(plainPath) -> plainPath
            else -> return null
        }
        val expectedSize = addressToSize[hitKey] ?: addressToSize[uriString] ?: return true
        if (image.size == expectedSize) return true
        // 地址命中但大小不符：不采信这个地址、转身份定夺
        Log.d("MainViewModel", "地址命中但大小不符（疑似地址易主）：${image.name} uri=$uriString 期望=$expectedSize 实际=${image.size}")
        return false
    }

    /**
     * 检查图片 URI 是否在标签路径集合中：地址（含大小复核）→ 大小预筛 → 内容身份，三段式。
     * 预筛只用于"地址未命中"的条目：大小不在候选集 → 直接判定"不可能是集合成员"，跳过昂贵的身份计算。
     * （图片 SHA-256 / 视频封面帧 dHash；不再限定 file://，安全模式两个方向都覆盖）
     */
    private suspend fun isUriInTagSet(
        image: ImageItem,
        uriSet: Set<String>,
        addressToSize: Map<String, Long>,
        allTags: List<TagData>,
        gate: SizeGate?,
        stats: FilterStats?
    ): Boolean {
        val verdict = addressHitVerdict(image, uriSet, addressToSize)
        if (verdict == true) return true
        // verdict == false：地址不可信，仍走身份定夺（保留"原件被改写"的兜底）
        if (verdict == null && gate?.canSkip(image.size) == true) {
            stats?.let { it.prefilterSkipped++ }
            return false
        }

        val identity = identityOrNull(image, stats, "集合判定") ?: return false
        stats?.let { it.identityComputed++ }
        return allTags.any { tagData -> tagHasIdentity(tagData, identity, image.size) }
    }

    /**
     * 标签筛选的判定：地址（含大小复核）→ 大小预筛 → 内容身份，三段式；与地址形态变化（安全模式、换机）无关。
     * 预筛命中任一集合"不可能包含"即跳过（交集必为空）；"地址命中但大小不符"不预筛，仍由身份定夺。
     */
    private suspend fun matchesTagPath(
        image: ImageItem,
        uriSet: Set<String>,
        effectiveTagIdsPerFilter: List<Set<Long>>,
        addressToSize: Map<String, Long>,
        allTags: List<TagData>,
        gates: List<SizeGate>,
        stats: FilterStats
    ): Boolean {
        val verdict = addressHitVerdict(image, uriSet, addressToSize)
        if (verdict == true) return true
        if (verdict == null && gates.any { it.canSkip(image.size) }) {
            stats.prefilterSkipped++
            return false
        }

        val identity = identityOrNull(image, stats, "标签判定") ?: return false
        stats.identityComputed++
        return effectiveTagIdsPerFilter.all { tagIdSet ->
            tagIdSet.any { tagId ->
                allTags.any { it.id == tagId && tagHasIdentity(it, identity, image.size) }
            }
        }
    }

    /** 筛选过程的统计（诊断用：预筛跳过了多少条、真正算了多少身份、内存不足跳过多少条） */
    private class FilterStats {
        var prefilterSkipped = 0
        var identityComputed = 0
        var oomSkipped = 0
    }

    /**
     * 计算条目身份；内存不足时**可见地**跳过（返回 null，调用方按"不是成员"处理），其它异常照抛。
     *
     * 只降级 `OutOfMemoryError`：它是 Error，`catch (Exception)` 接不住，而这正是
     * "点标签没反应 → 闪退"的直接机制。不捕 `CancellationException`——吞掉它会让协程取消失效。
     * 降级必须可见：`Log.w` + 计入统计，不静默。
     */
    private suspend fun identityOrNull(image: ImageItem, stats: FilterStats?, where: String): String? =
        try {
            VideoIdentityUtils.identityOf(context, image.uri, image.isVideo, image.size)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e is OutOfMemoryError) {
                if (stats != null) stats.oomSkipped++
                Log.w("MainViewModel", "内存不足，跳过 1 条（$where）：${e.message}")
                null
            } else throw e
        }

    /**
     * 大小预筛门：判定"该条目在尺寸上不可能属于该标签集合"，用于跳过身份计算。
     * 前提是"同内容必同大小"（ADR 0006）。
     *
     * **残缺身份不参与候选**（ADR 0010）：缺尺寸的身份（原件已删除、或安全模式打标签时取不到大小）
     * 只保留"地址"这一级能力，不进候选尺寸集。早期实现是"任一身份缺尺寸 → 整门作废"，真机上
     * 48/173 个标签被 171 条残缺记录一举击穿，退化成对全库逐项算身份（分钟级 + OOM）。
     * 只有当一条完整身份都没有时才作废——那时确实没有可用的候选尺寸。
     */
    private class SizeGate(private val sizes: Set<Long>, private val complete: Boolean) {
        fun canSkip(itemSize: Long): Boolean =
            complete && itemSize > 0 && itemSize !in sizes
    }

    /** 收集标签集合的候选尺寸（只收完整身份） */
    private fun buildSizeGate(tagIds: Set<Long>, allTags: List<TagData>): SizeGate {
        if (tagIds.isEmpty()) return SizeGate(emptySet(), false)
        val sizes = HashSet<Long>()
        var incomplete = 0
        for (tag in allTags) {
            if (tag.id !in tagIds) continue
            for (hash in tag.imageHashes) {
                val size = tag.hashToFileSizeMap[hash]
                if (size == null || size <= 0) {
                    incomplete++
                    continue
                }
                sizes.add(size)
            }
        }
        if (sizes.isEmpty()) {
            if (incomplete > 0) {
                Log.w(
                    "MainViewModel",
                    "大小预筛：标签集合 $tagIds 的 $incomplete 条身份全部残缺（无尺寸）→ 门作废，本集合无法预筛"
                )
            }
            return SizeGate(emptySet(), false)
        }
        if (incomplete > 0) {
            // 缺口可见：不静默兜底，明确告知有多少条被降级为"只靠地址"
            Log.w(
                "MainViewModel",
                "大小预筛：标签集合 $tagIds 有 $incomplete 条残缺身份被忽略（完整候选尺寸 ${sizes.size} 个）"
            )
        }
        return SizeGate(sizes, true)
    }

    /**
     * 身份是否命中某个标签：图片直接算（保留"改写/重编码"兜底）；
     * 视频还需大小一致——dHash 是弱哈希，大小是 ADR 0006 要求的必需护栏（未记录大小则保守通过）。
     */
    private fun tagHasIdentity(tagData: TagData, identity: String, itemSize: Long): Boolean {
        if (!tagData.imageHashes.contains(identity)) return false
        if (!VideoIdentityUtils.isVideoIdentity(identity)) return true
        val recorded = tagData.hashToFileSizeMap[identity] ?: return true
        return itemSize <= 0 || recorded == itemSize
    }

    /**
     * 构建"地址 → 期望大小"映射，供地址命中后的复核使用。
     * 从标签文件缓存读取；没有大小记录的地址会退化为"命中即通过"。
     */
    private fun buildAddressToSizeMap(): Map<String, Long> {
        val tags = com.example.yumoflatimagemanager.data.model.TagFileManager.getAllTags()
        if (tags.isEmpty()) return emptyMap()
        val map = HashMap<String, Long>()
        for (tagData in tags) {
            for ((hash, address) in tagData.hashToPathMap) {
                tagData.hashToFileSizeMap[hash]?.let { map[address] = it }
            }
            for ((hash, address) in tagData.hashToFilePathMap) {
                tagData.hashToFileSizeMap[hash]?.let { map[address] = it }
            }
        }
        return map
    }
    
    // 清除所有排除模式（委托）
    fun clearTagExclusions() {
        _tagViewModel.clearTagExclusions()
        clearFilterCache()
    }
    
    // 添加标签引用（多对多关系）
    fun addTagReference(parentTagId: Long, childTagId: Long) {
        viewModelScope.launch {
            val success = tagRepo.addTagReference(parentTagId, childTagId)
            if (!success) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        "添加引用失败：检测到自循环/祖先-子孙循环",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } else {
                // 触发引用刷新
                _tagViewModel.triggerTagReferenceRefresh()
                // 更新相关标签的统计信息
                updateTagStatistics(parentTagId)
                updateTagStatistics(childTagId)
                
                // 检查父标签是否需要切换到有引用组
                val allTags = tagsFlow.first()
                val parentTag = allTags.find { it.tag.id == parentTagId }
                if (parentTag != null && parentTag.referencedTags.isEmpty()) {
                    // 父标签之前没有引用，现在有了，需要切换到有引用组
                    handleTagGroupSwitch(parentTagId, true)
                }
            }
        }
    }
    
    // 移除标签引用
    fun removeTagReference(parentTagId: Long, childTagId: Long) {
        viewModelScope.launch {
            tagRepo.removeTagReference(parentTagId, childTagId)
            // 触发引用刷新
            _tagViewModel.triggerTagReferenceRefresh()
            // 更新相关标签的统计信息
            clearTagStatisticsCacheForTag(parentTagId)
            clearTagStatisticsCacheForTag(childTagId)
            clearTagStatisticsCacheForTag(-1L) // 更新未分类标签统计
            
            // 检查父标签是否需要切换到普通组
            val allTags = tagsFlow.first()
            val parentTag = allTags.find { it.tag.id == parentTagId }
            if (parentTag != null && parentTag.referencedTags.isEmpty()) {
                // 父标签现在没有引用了，需要切换到普通组
                handleTagGroupSwitch(parentTagId, false)
            }
        }
    }
    
    // 删除标签（同步 filter 状态 + 委托）
    fun deleteTag() {
        _tagViewModel.tagToDelete?.let { tag ->
            if (_tagViewModel.activeTagFilterIds.contains(tag.id)) {
                _tagViewModel.toggleTagFilter(tag.id)
                clearFilterCache()
            }
            viewModelScope.launch {
                tagRepo.deleteTag(tag.id)
                removeTagCoverPersistence(tag.id)
                updateTagStatistics(tag.id)
                if (tag.parentId != null) updateTagStatistics(tag.parentId)
            }
        }
        _tagViewModel.hideDeleteTagDialog()
    }
    
    // 左滑删除标签（带撤回功能 - 委托）
    fun deleteTagWithUndo(tag: com.example.yumoflatimagemanager.data.local.TagEntity) {
        if (_tagViewModel.activeTagFilterIds.contains(tag.id)) {
            _tagViewModel.toggleTagFilter(tag.id)
            clearFilterCache()
        }
        removeTagCoverPersistence(tag.id)
        _tagViewModel.deleteTagWithUndo(tag)
        viewModelScope.launch {
            updateTagStatistics(tag.id)
            if (tag.parentId != null) updateTagStatistics(tag.parentId)
        }
    }
    
    // 撤回删除（委托）
    fun undoDeleteTag() {
        val cache = _tagViewModel.recentlyDeletedTag ?: return
        _tagViewModel.undoDeleteTag()
        viewModelScope.launch {
            updateTagStatistics(cache.tag.id)
            if (cache.tag.parentId != null) updateTagStatistics(cache.tag.parentId)
        }
    }
    
    // 标签统计信息缓存
    private val tagStatisticsCache = mutableMapOf<Long, com.example.yumoflatimagemanager.data.local.TagStatistics>()
    private val statisticsUpdateJobs = mutableMapOf<Long, Job>()
    
    // 更新标签统计信息 - 优化版本（支持懒加载）
    fun updateTagStatistics(tagId: Long) {
        // 取消之前的更新任务，避免重复计算
        statisticsUpdateJobs[tagId]?.cancel()
        
        // 检查缓存，如果缓存存在且时间不超过5分钟，直接使用缓存
        val cachedStats = tagStatisticsCache[tagId]
        if (cachedStats != null) {
            _tagViewModel.updateTagStatistic(tagId, cachedStats)
            return
        }
        
        // 对于未分类标签，确保媒体内容已加载
        if (tagId == -1L) {
            // 确保媒体内容已加载
            mediaContentManager.loadAllMedia()
        }
        
        // 异步计算统计信息
        val job = viewModelScope.launch(Dispatchers.IO) {
            try {
                val statistics = if (tagId == -1L) {
                    // 为"未分类"标签创建虚拟统计
                    val taggedPaths = tagRepo.getAllTaggedMediaPaths()
                    // 获取所有媒体内容，而不仅仅是当前相册的图片
                    val allMediaImages = mediaContentManager.allImages + mediaContentManager.allVideos
                    val allImagePaths = allMediaImages.map { it.uri.toString() }
                    val untaggedPaths = allImagePaths.filter { !taggedPaths.contains(it) }
                    com.example.yumoflatimagemanager.data.local.TagStatistics(
                        tagId = -1L,
                        directImageCount = untaggedPaths.size,
                        totalImageCount = untaggedPaths.size,
                        referencedCount = 0
                    )
                } else {
                    tagRepo.getTagStatistics(tagId)
                }
                
                // 更新缓存
                tagStatisticsCache[tagId] = statistics
                
                // 在主线程更新UI
                withContext(Dispatchers.Main) {
                    _tagViewModel.updateTagStatistic(tagId, statistics)
                }
            } catch (e: Exception) {
                // 只在非取消异常时记录错误日志
                if (e !is kotlinx.coroutines.CancellationException) {
                    Log.e("MainViewModel", "更新标签统计信息失败: $tagId", e)
                }
                // 取消异常是正常行为，不需要记录
            } finally {
                statisticsUpdateJobs.remove(tagId)
            }
        }
        
        statisticsUpdateJobs[tagId] = job
    }
    
    // 批量更新标签统计信息 - 优化版本
    fun updateTagStatisticsBatch(tagIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            // 分批处理，避免一次性处理大量标签
            val batchSize = 5
            tagIds.chunked(batchSize).forEach { batch ->
                batch.forEach { tagId ->
                    updateTagStatistics(tagId)
                }
                // 批次间延迟，避免过度占用资源
                kotlinx.coroutines.delay(100)
            }
        }
    }
    
    // 智能批量更新标签统计信息 - 只更新未缓存的
    fun updateTagStatisticsBatchIfNeeded(tagIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            // 过滤出未缓存的标签ID
            val uncachedTagIds = tagIds.filter { tagId ->
                !tagStatisticsCache.containsKey(tagId) && !statisticsUpdateJobs.containsKey(tagId)
            }
            
            if (uncachedTagIds.isNotEmpty()) {
                Log.d("MainViewModel", "需要更新 ${uncachedTagIds.size} 个标签的统计信息")
                updateTagStatisticsBatch(uncachedTagIds)
            } else {
                Log.d("MainViewModel", "所有标签统计信息已缓存，跳过更新")
            }
        }
    }
    
    /**
     * 更新所有标签的统计信息
     */
    fun updateAllTagStatistics() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 惰性回收检查：顺带处理过期删除档案（图片复活则保留标签，确认消失则解绑）
                runCatching {
                    com.example.yumoflatimagemanager.data.model.TagRecycleManager.performLazyRecycleCheck(
                        tagRepo = tagRepo,
                        liveMedia = (mediaContentManager.allImages + mediaContentManager.allVideos + mediaContentManager.allPrivateImages)
                            .map { com.example.yumoflatimagemanager.data.model.TagRecycleManager.LiveMedia(it.uri.toString(), it.size) }
                    )
                }

                // 媒体地址校准：用身份 + 大小把标签地址与当前媒体库对上。
                // 地址只是缓存，换机/安全模式切换后自动重建，用户零感知（见 ADR 0006）。内置节流。
                runCatching {
                    com.example.yumoflatimagemanager.feature.tag.manager.TagAddressReconciler.reconcileIfDue(
                        context = context,
                        media = mediaContentManager.allImages + mediaContentManager.allVideos + mediaContentManager.allPrivateImages
                    )
                }

                // 获取所有标签ID
                val allTags = tagRepo.getAllTags().first()
                val allTagIds = allTags.map { it.id } + listOf(-1L) // 包括未分类标签
                
                // 批量更新统计信息
                updateTagStatisticsBatch(allTagIds)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * 根据标签ID获取标签名称
     */
    suspend fun getTagNameById(tagId: Long): String? {
        return try {
            tagRepo.getTagById(tagId)?.name
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * 获取所有标签及其子标签信息
     */
    suspend fun getAllTagsWithChildren(): List<com.example.yumoflatimagemanager.data.local.TagWithChildren> {
        return try {
            tagRepo.observeRootTags().first()
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }
    
    // 清理统计信息缓存
    fun clearTagStatisticsCache() {
        tagStatisticsCache.clear()
        statisticsUpdateJobs.values.forEach { it.cancel() }
        statisticsUpdateJobs.clear()
    }
    
    // 清理特定标签的统计信息缓存
    private fun clearTagStatisticsCacheForTag(tagId: Long) {
        tagStatisticsCache.remove(tagId)
        statisticsUpdateJobs[tagId]?.cancel()
        statisticsUpdateJobs.remove(tagId)
        
        // 立即重新计算该标签的统计信息
        updateTagStatistics(tagId)
        
        // 异步更新所有父标签的统计信息（包括引用父标签）
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 获取所有父标签ID（包括直接父标签和引用父标签）
                val parentTagIds = tagRepo.getParentTagIds(tagId)
                
                // 递归更新所有父标签的统计信息
                parentTagIds.forEach { parentTagId ->
                    // 清理父标签的缓存
                    tagStatisticsCache.remove(parentTagId)
                    statisticsUpdateJobs[parentTagId]?.cancel()
                    statisticsUpdateJobs.remove(parentTagId)
                    
                    // 重新计算父标签的统计信息
                    updateTagStatistics(parentTagId)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    // ============ 标签结构缓存（聚焦优化：秒开标签网格） ============
    // 内存态结构缓存：key=tagId -> TagWithChildren。量级=标签数，有界且不随图片数增长。
    // 失效由 tagsFlow(Drop后)流驱动：任何标签增删改/引用/移动/refresh 都会让 DB 发新数据 → 自动失效，避免脏读。
    private val tagStructureCache =
        mutableMapOf<Long, com.example.yumoflatimagemanager.data.local.TagWithChildren?>()

    // 封面回写去抖：网格首开批量算出缺省封面后统一落盘，避免逐卡片整份写 album.json
    private val pendingTagCovers = mutableMapOf<Long, Uri?>()
    private var tagCoverFlushJob: Job? = null

    // 失效结构缓存（结构变化时整体失效，保持简单）
    private fun invalidateTagStructureCache() {
        tagStructureCache.clear()
    }

    // 为 UI 加载任意标签的 TagWithChildren（含直接引用标签与直接引用）
    // 已做内存缓存 + 内部并行：避免每次打开网格都串行 N 次 DB 查询
    suspend fun getTagWithChildrenForUi(tagId: Long): com.example.yumoflatimagemanager.data.local.TagWithChildren? {
        if (tagStructureCache.containsKey(tagId)) {
            return tagStructureCache[tagId]
        }
        val result = withContext(Dispatchers.IO) {
            coroutineScope {
                // 三个数据源并行取，显著降低单个标签的串行延迟
                val tagDeferred = async { tagRepo.getTagById(tagId) }
                val childrenDeferred = async { tagRepo.getTagsByParentId(tagId) }
                val refsDeferred = async { tagRepo.getTagReferences(tagId) }
                val tag = tagDeferred.await() ?: return@coroutineScope null
                com.example.yumoflatimagemanager.data.local.TagWithChildren(
                    tag,
                    childrenDeferred.await(),
                    refsDeferred.await().map { ref ->
                        com.example.yumoflatimagemanager.data.local.TagReferenceEntity(
                            parentTagId = tagId,
                            childTagId = ref.tag.id,
                            sortOrder = ref.referenceSortOrder
                        )
                    }
                )
            }
        }
        tagStructureCache[tagId] = result
        return result
    }

    // 获取某父标签下「子标签网格」需要的全部卡片数据（直接子标签 + 引用标签合并去重，并补齐每个子标签的完整结构）
    // 逐卡片交由 getTagWithChildrenForUi 的内存缓存兜底，整体用 coroutineScope 并行，标签再多也不再串行等待
    suspend fun getTagGridChildren(parentTagId: Long): List<com.example.yumoflatimagemanager.data.local.TagWithChildren> =
        withContext(Dispatchers.IO) {
            val parent = getTagWithChildrenForUi(parentTagId) ?: return@withContext emptyList()
            val refChildren = parent.referencedTags.mapNotNull { ref ->
                getTagWithChildrenForUi(ref.childTagId)?.tag
            }
            val allChildren = (parent.children + refChildren).distinctBy { it.id }
            coroutineScope {
                allChildren.map { child ->
                    async {
                        getTagWithChildrenForUi(child.id) ?: com.example.yumoflatimagemanager.data.local.TagWithChildren(
                            tag = child,
                            children = emptyList(),
                            referencedTags = emptyList()
                        )
                    }
                }.map { it.await() }
            }
        }

    // 封面回写入队：卡片算出缺省封面后调用，去抖合并为一次 album.json 全量写
    fun queueTagCoverPersist(tagId: Long, uri: Uri?) {
        if (uri == null) return
        pendingTagCovers[tagId] = uri
        tagCoverFlushJob?.cancel()
        tagCoverFlushJob = viewModelScope.launch {
            delay(400) // 去抖窗口：合并首开的多张缺省封面为单次落盘
            flushPendingTagCovers()
        }
    }

    // 一次性把待持久化封面写入 tagCoverUris（内存态 + album.json）
    private fun flushPendingTagCovers() {
        if (pendingTagCovers.isEmpty()) return
        val cfg = ConfigManager.readAlbumConfig()
        var dirty = false
        pendingTagCovers.forEach { (tagId, uri) ->
            val key = "tag_$tagId"
            val value = uri.toString()
            if (cfg.tagCoverUris[key] != value) {
                cfg.tagCoverUris[key] = value
                dirty = true
            }
            // 同步内存响应式封面，驱动 UI 立即更新
            tagCoverUris = tagCoverUris + (tagId to uri)
        }
        pendingTagCovers.clear()
        if (dirty) ConfigManager.writeAlbumConfig(cfg)
    }

    // 清理残留封面 key：删除/合并标签时联动移除，启动时扫一次兜底，防止 tagCoverUris 无界堆积
    private fun removeTagCoverPersistence(tagId: Long) {
        val cfg = ConfigManager.readAlbumConfig()
        val key = "tag_$tagId"
        if (cfg.tagCoverUris.remove(key) != null) {
            ConfigManager.writeAlbumConfig(cfg)
        }
    }

    private suspend fun pruneStaleTagCovers() {
        try {
            val cfg = ConfigManager.readAlbumConfig()
            if (cfg.tagCoverUris.isEmpty()) return
            // 标签表可能尚未迁移完成，为空时跳过清理，避免误删
            val tags = tagRepo.getAllTagsList().map { it.id }.toSet()
            if (tags.isEmpty()) return
            val toRemove = cfg.tagCoverUris.keys.filter { key ->
                key.removePrefix("tag_").toLongOrNull()?.let { it !in tags } ?: true
            }
            if (toRemove.isNotEmpty()) {
                toRemove.forEach { cfg.tagCoverUris.remove(it) }
                ConfigManager.writeAlbumConfig(cfg)
            }
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "清理过期标签封面失败: ${e.message}")
        }
    }

    // 获取标签的第一张图片路径（用于标签相册封面）
    suspend fun getFirstMediaPathForTag(tagId: Long): String? {
        // 1. 先查 media_tag_cross_ref（最快）
        val paths = tagRepo.getMediaPathsByAnyTag(listOf(tagId))
        if (paths.isNotEmpty()) return paths.first()
        // 2. 查 TagEntity.hashToPathMap
        try {
            val tag = tagRepo.getTagById(tagId) ?: return null
            if (tag.hashToPathMap.isNotBlank() && tag.hashToPathMap != "{}") {
                val map = com.google.gson.Gson().fromJson(tag.hashToPathMap, Map::class.java)
                if (map is Map<*, *> && map.isNotEmpty()) {
                    val first = map.values.firstOrNull()?.toString()
                    if (first != null) return first
                }
            }
        } catch (e: Exception) { Log.e("MainViewModel", "获取标签封面路径(JSON解析)失败", e) }
        // 3. 查文件存储的 TagData
        try {
            val tagData = com.example.yumoflatimagemanager.data.model.TagFileManager.readTag(tagId)
            if (tagData != null) {
                if (tagData.hashToPathMap.isNotEmpty()) {
                    return tagData.hashToPathMap.values.first()
                }
                if (tagData.hashToFilePathMap.isNotEmpty()) {
                    return tagData.hashToFilePathMap.values.first()
                }
                if (tagData.mediaPaths.isNotEmpty()) {
                    return tagData.mediaPaths.first()
                }
            }
        } catch (e: Exception) { Log.e("MainViewModel", "获取标签封面路径(TagFile)失败", e) }
        // 4. 回退：查后代标签（子标签有图片则用子标签的图片做封面）
        try {
            val descendantIds = tagRepo.getDescendantTagIds(tagId).filter { it != tagId }
            if (descendantIds.isNotEmpty()) {
                val descendantPaths = tagRepo.getMediaPathsByAnyTag(descendantIds)
                if (descendantPaths.isNotEmpty()) return descendantPaths.first()
            }
        } catch (e: Exception) { Log.e("MainViewModel", "获取标签封面路径(后代标签)失败", e) }
        return null
    }

    /**
     * 获取标签相册排序后的第一张图片URI（用于封面）
     * 根据标签的sortConfig排序后取第一张
     */
    suspend fun getFirstMediaUriForTag(tagId: Long, sortConfig: com.example.yumoflatimagemanager.data.SortConfig): Uri? {
        return withContext(Dispatchers.IO) {
            val descendantIds = tagRepo.getDescendantTagIds(tagId)
            val allIds = listOf(tagId) + descendantIds
            val mediaPaths = tagRepo.getMediaPathsByAnyTag(allIds)
            val pathSet = mediaPaths.toHashSet()

            // 封面池并入私密图：安全模式下纯私密标签的封面不再必然空白
            // （保持纯地址匹配——封面是逐标签调用的高频轻量操作，不走身份计算）
            val allMedia = mediaContentManager.allImages + mediaContentManager.allVideos +
                mediaContentManager.allPrivateImages
            val filtered = allMedia.filter { it.uri.toString() in pathSet }
            val sorted = com.example.yumoflatimagemanager.media.MediaManager.sortImages(filtered, sortConfig)

            // 取第一张非视频图片作为封面
            for (item in sorted) {
                if (!item.isVideo) return@withContext item.uri
            }
            sorted.firstOrNull()?.uri
        }
    }

    // 批量添加/移除标签（委托给 TagViewModelNew）
    fun addSelectedTagsToImages() {
        if (_tagViewModel.selectedTagIdsForOperation.isEmpty() || selectedImages.isEmpty()) return
        val targets = selectedImages
        val tagIds = _tagViewModel.selectedTagIdsForOperation.filter { it != -1L }
        viewModelScope.launch {
            val result = _tagViewModel.addTagsToSelectedImagesBatch(tagIds, targets)
            withContext(Dispatchers.Main) {
                setTagFlash(result.greenUris, result.redUris)
                val addedCount = result.greenUris.size
                val skippedCount = result.redUris.size
                val names = result.tagNames.joinToString("、")
                val message = when {
                    result.failureCount > 0 && addedCount > 0 -> "已添加${addedCount}张图片到${names}，${skippedCount}张已存在，${result.failureCount}张失败"
                    result.failureCount > 0 -> "添加失败：${names}"
                    addedCount > 0 && skippedCount > 0 -> "已添加${addedCount}张图片到${names}，${skippedCount}张已存在"
                    addedCount > 0 -> "已添加${addedCount}张图片到${names}"
                    else -> "选中的图片都已有标签 ${names}"
                }
                Toast.makeText(context, message, if (result.failureCount > 0) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
            }
            _tagViewModel.clearTagSelection()
            _tagViewModel.hideTagSelectionDialog()
            // 4.2 秒后清除边框闪烁（比淡出时长 4 秒稍长，保证动画播完）
            launch {
                kotlinx.coroutines.delay(4200)
                clearTagFlash()
            }
        }
    }
    
    fun removeSelectedTagsFromImages() {
        if (_tagViewModel.selectedTagIdsForOperation.isEmpty() || selectedImages.isEmpty()) return
        // 使用 TagViewModelNew 的 removeTagFromSelectedImages
        viewModelScope.launch {
            _tagViewModel.selectedTagIdsForOperation.forEach { tagId ->
                if (tagId != -1L) {
                    _tagViewModel.removeTagFromSelectedImages(selectedImages, tagId)
                }
            }
            _tagViewModel.clearTagSelection()
            _tagViewModel.hideTagSelectionDialog()
        }
    }
    
    // 为选中的图片添加标签（委托）
    fun addTagToSelectedImages(tagId: Long) {
        if (tagId == -1L || selectedImages.isEmpty()) return
        _tagViewModel.addTagToSelectedImages(selectedImages, tagId)
        _tagViewModel.hideTagSelectionDialog()
    }
    
    // 从选中的图片中移除标签（委托）
    fun removeTagFromSelectedImages(tagId: Long) {
        if (tagId == -1L || selectedImages.isEmpty()) return
        _tagViewModel.removeTagFromSelectedImages(selectedImages, tagId)
        _tagViewModel.hideTagSelectionDialog()
    }
    
    // 获取标签的完整图片路径（包含所有引用标签和引用标签）
    fun getTagMediaPaths(tagId: Long): List<String> {
        return runBlocking {
            val descendantIds = tagRepo.getDescendantTagIds(tagId)
            val allTagIds = listOf(tagId) + descendantIds
            tagRepo.getMediaPathsByAnyTag(allTagIds)
        }
    }

    fun clearTagFilters() { 
        _tagViewModel.clearAllTagFilters()
        // 持久化清除的标签状态，确保在页面切换或重启后也生效
        _tagViewModel.saveCurrentTagState()
        // 清理过滤缓存并触发过滤更新，避免视觉与实际过滤不一致
        clearFilterCache()
    }
    
    // 保存/恢复网格滚动位置
    fun saveGridScroll(firstIndex: Int, firstOffset: Int) {
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 更新默认相册的滚动位置
        albumConfig.gridScrollPositions["default"] = ScrollPosition(firstIndex, firstOffset)
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
    }
    
    fun loadGridScroll(): Pair<Int, Int> {
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 获取默认相册的滚动位置
        val scrollPosition = albumConfig.gridScrollPositions["default"] ?: ScrollPosition()
        return scrollPosition.index to scrollPosition.offset
    }
    
    /**
     * 清除已保存的滚动位置数据
     */
    fun clearSavedScrollPosition() {
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 清除默认相册的滚动位置
        albumConfig.gridScrollPositions.remove("default")
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
    }
    
    /**
     * 应用重启时清除滚动位置（在Application中调用）
     */
    fun clearScrollPositionOnAppRestart() {
        clearSavedScrollPosition()
    }
    
    /**
     * 检查标签是否已应用到选中的图片上
     * 在选择模式下，只有当所有选中的图片都包含该标签时才返回true
     */
    fun isTagAppliedToSelected(tagId: Long): Boolean {
        if (selectedImages.isEmpty()) return false
        
        // 使用tagRepo来检查所有选中的图片是否都包含该标签
        // 由于这是在UI线程上调用的，我们需要在协程中执行异步操作
        var result = false
        val job = viewModelScope.launch(Dispatchers.IO) {
            val mediaPaths = selectedImages.map { it.uri.toString() }
            result = tagRepo.areAllMediaTagged(mediaPaths, tagId)
        }
        // 等待协程完成
        runBlocking { job.join() }
        
        return result
    }
    
    // 当前选中的相册
    val selectedAlbum: Album?
        get() = albumManager.selectedAlbum
    
    // 是否处于选择模式
    val isSelectionMode: Boolean
        get() = selectionManager.isSelectionMode
    
    // 当前选中的图片列表
    val selectedImages: List<ImageItem>
        get() = selectionManager.selectedImages
    
    // 当前显示的屏幕
    val currentScreen: Screen
        get() = screenManager.currentScreen
    
    // 获取刷新key，用于强制组件重新创建
    val refreshKey: Int
        get() = refreshManager.refreshKey
    
    // 获取相册列表 - 使用可观察的状态变量
    var mainAlbums: List<Album> by mutableStateOf(emptyList())
        private set
    
    var customAlbums: List<Album> by mutableStateOf(emptyList())
        private set
    
    // 标签相册封面URI映射（tagId -> coverUri），排序变化后自动更新
    var tagCoverUris: Map<Long, Uri?> by mutableStateOf(emptyMap())
        private set
    
    val mergedAlbums: List<Album>
        get() = albumManager.mergedAlbums
    
    // 所有相册列表
    val albums: List<Album>
        get() = mergedAlbums
    
    // 导航到相册列表
    fun navigateToAlbums() {
        // 清空移动图片标记
        clearMovedImages()
        // 只刷新选择模式状态，不刷新所有UI状态
        refreshManager.refreshSelectionMode()
        screenManager.navigateToAlbums()
        // 同化检查（返回主页面时触发）
        com.example.yumoflatimagemanager.secure.SecureModeManager.requestAssimilation(context)
    }

    // 导航到设置页面
    fun navigateToSettings() {
        // 进入设置时也刷新选择模式状态
        refreshManager.refreshSelectionMode()
        screenManager.navigateToSettings()
    }

    // 导航到关于页面
    fun navigateToAbout() {
        // 进入关于页时也刷新选择模式状态
        refreshManager.refreshSelectionMode()
        screenManager.navigateToAbout()
    }
    
    // 导航到分类相册编辑页面
    fun navigateToAlbumEdit() {
        refreshManager.refreshSelectionMode()
        screenManager.navigateToAlbumEdit()
    }
    
    // 更新滚动位置
    fun updateScrollPosition(isNearTop: Boolean) {
        uiStateManager.updateScrollPosition(isNearTop)
    }
    
    // 刷新媒体内容
    fun refreshMedia(onDone: (() -> Unit)? = null) {
        // 先异步加载所有媒体内容，然后再加载相册数据
        viewModelScope.launch {
            // 在IO线程中异步加载媒体内容和私密相册内容
            withContext(Dispatchers.IO) {
                mediaContentManager.loadAllMedia()
                // 在IO线程预加载私密相册内容，避免loadAlbumData在主线程执行文件I/O
                val privateIds = com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(context)
                if (privateIds.isNotEmpty()) {
                    mediaContentManager.loadPrivateContent(context, privateIds)
                } else if (mediaContentManager.privateAlbums.isNotEmpty()) {
                    mediaContentManager.loadPrivateContent(context, emptyList())
                }
            }

            // 在主线程中更新UI数据（loadPrivateContent缓存已命中，不阻塞）
            withContext(Dispatchers.Main) {
                loadAlbumData()
                // 刷新标签统计信息
                updateAllTagStatistics()
                onDone?.invoke()
            }
        }
    }
    
    /**
     * 刷新UI状态
     */
    fun refreshUI() {
        refreshManager.refreshAll()
    }
    
    /**
     * 从当前视图立即移除指定 ID 的图片，不等 refreshMedia。
     * 适用于删除、移动等操作后，用户即时看到变化。
     */
    private fun removeImagesFromView(imageIds: Set<String>) {
        viewModelScope.launch(Dispatchers.Main) {
            images = images.filter { it.id !in imageIds }
            _filteredImagesFlow.value = _filteredImagesFlow.value.filter { it.id !in imageIds }
        }
    }
    
    // 当前相册的网格列数
    var gridColumnCount by mutableStateOf(4)
    
    // 主页面相册列表的网格列数
    var albumsGridColumnCount by mutableStateOf(4)

    private fun hasStoragePermission(): Boolean {
        return PermissionsManager.hasRequiredPermissions(context)
    }
    
    /**
     * 获取当前屏幕方向
     * @return Configuration.ORIENTATION_PORTRAIT 或 Configuration.ORIENTATION_LANDSCAPE
     */
    private fun getCurrentOrientation(): Int {
        return context.resources.configuration.orientation
    }
    
    /**
     * 根据屏幕方向更新主页面网格列数
     */
    fun updateAlbumsGridColumnCountForOrientation() {
        if (!hasStoragePermission()) return
        val orientation = getCurrentOrientation()
        val albumConfig = ConfigManager.readAlbumConfig()
        albumsGridColumnCount = when (orientation) {
            android.content.res.Configuration.ORIENTATION_LANDSCAPE -> {
                albumConfig.albumsGridColumns.landscape
            }
            else -> {
                albumConfig.albumsGridColumns.portrait
            }
        }
    }
    
    /**
     * 根据屏幕方向更新当前相册网格列数
     */
    private fun updateGridColumnCountForOrientation(album: Album) {
        if (!hasStoragePermission()) return
        val orientation = getCurrentOrientation()
        val albumConfig = ConfigManager.readAlbumConfig()
        val gridColumns = albumConfig.gridColumns[album.id]
        gridColumnCount = when (orientation) {
            android.content.res.Configuration.ORIENTATION_LANDSCAPE -> {
                gridColumns?.landscape ?: 6
            }
            else -> {
                gridColumns?.portrait ?: 4
            }
        }
    }
    
    // 相册中的图片列表
    var images: List<ImageItem> by mutableStateOf(emptyList())
        private set
    
    // 滚动位置状态
    val isAlbumDetailNearTop: Boolean
        get() = uiStateManager.isNearTop
    
    // 已移动图片的文件名集合（当前视图有效，离开页面清空）
    private var _movedImageNames by mutableStateOf<Set<String>>(emptySet())
    val movedImageNames: Set<String> get() = _movedImageNames
    
    fun addMovedImageName(name: String) {
        _movedImageNames = _movedImageNames + name
    }
    
    fun clearMovedImages() {
        _movedImageNames = emptySet()
    }
    
    // 进行中的移动/复制操作涉及的图片 id（乐观更新期间防止缓存闪回）
    private var _pendingOperationImageIds by mutableStateOf<Set<String>>(emptySet())
    val pendingOperationImageIds: Set<String> get() = _pendingOperationImageIds
    
    private fun addPendingOperationImageIds(ids: Set<String>) {
        _pendingOperationImageIds = _pendingOperationImageIds + ids
    }
    
    private fun removePendingOperationImageIds(ids: Set<String>) {
        _pendingOperationImageIds = _pendingOperationImageIds - ids
    }
    
    // 打标签后的边框闪烁状态（绿=新增，红=已存在重复）
    private var _tagFlashGreen by mutableStateOf<Set<String>>(emptySet())
    private var _tagFlashRed by mutableStateOf<Set<String>>(emptySet())
    val tagFlashGreen: Set<String> get() = _tagFlashGreen
    val tagFlashRed: Set<String> get() = _tagFlashRed
    
    fun setTagFlash(green: Set<String>, red: Set<String>) {
        _tagFlashGreen = green
        _tagFlashRed = red
    }
    
    fun clearTagFlash() {
        _tagFlashGreen = emptySet()
        _tagFlashRed = emptySet()
    }
    
    // 移动对话框是否显示
    val showMoveDialog: Boolean
        get() = uiStateManager.isMoveDialogVisible
    
    // 创建相册对话框是否显示
    val showCreateAlbumDialog: Boolean
        get() = uiStateManager.isCreateAlbumDialogVisible
    
    // 初始化
    init {
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.startStage("MainViewModel初始化")
        
        // 初始化启动缓存管理器
        com.example.yumoflatimagemanager.startup.StartupCacheManager.initialize(context)
        
        // 冷启动时清除滚动位置，热启动时保持
        if (isColdStart) {
            clearScrollPositionOnAppRestart()
        }
        
        // 恢复所有标签状态
        _tagViewModel.restoreAllTagStates()
        
        // 初始化主页面网格列数
        updateAlbumsGridColumnCountForOrientation()
        
        // 初始化水印功能
        watermarkOps.loadWatermarkPresets()
        
        // 设置媒体变化监听器
        mediaContentManager.setMediaChangeListener(object : MediaContentManager.MediaChangeListener {
            override fun onMediaChanged() {
                // 媒体内容变化时，在IO线程预加载私密内容再在主线程刷新相册数据
                viewModelScope.launch {
                    withContext(Dispatchers.IO) {
                        val privateIds = com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(context)
                        if (privateIds.isNotEmpty()) {
                            mediaContentManager.loadPrivateContent(context, privateIds)
                        } else if (mediaContentManager.privateAlbums.isNotEmpty()) {
                            mediaContentManager.loadPrivateContent(context, emptyList())
                        }
                    }
                    withContext(Dispatchers.Main) {
                        loadAlbumData()
                    }
                }
            }
        })
        
        // 标签结构变化即失效结构缓存（DB 层 flow：任何增删改/引用/移动/refresh 自动触发，保证不脏读）
        viewModelScope.launch {
            try {
                tagsFlow.drop(1).collect { invalidateTagStructureCache() }
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "标签结构监听失效异常: ${e.message}")
            }
        }

        // 启动后稍等标签就绪，扫一次清理残留封面 key（防 tagCoverUris 堆积）
        viewModelScope.launch(Dispatchers.IO) {
            try {
                delay(3000)
                pruneStaleTagCovers()
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "启动清理过期标签封面异常: ${e.message}")
            }
        }

        // 异步初始化：串行执行 加载缓存 → 初始化媒体 → 更新UI
        // 消除原来 loadCacheDataSync 和 initialize 并行导致的竞态条件
        viewModelScope.launch(Dispatchers.IO) {
            // 第一步：加载缓存（快速显示）
            try {
                val cachedAlbums = com.example.yumoflatimagemanager.startup.StartupCacheManager.loadAlbumsCache()
                if (cachedAlbums != null && cachedAlbums.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        updateAlbumsFromCache(cachedAlbums)
                    }
                    android.util.Log.d("MainViewModel", "缓存加载并显示成功，共${cachedAlbums.size}个相册")
                } else {
                    android.util.Log.d("MainViewModel", "没有可用的缓存数据")
                }
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "加载缓存失败: ${e.message}")
            }

            // 第二步：保证初始化媒体管理器
            try {
                mediaContentManager.initialize()
                android.util.Log.d("MainViewModel", "媒体管理器初始化完成")
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "媒体管理器初始化失败: ${e.message}")
            }

            // 第三步：始终用最新数据更新UI（覆盖缓存，消除竞态）
            withContext(Dispatchers.Main) {
                android.util.Log.d("MainViewModel", "加载最新相册数据到UI")
                loadAlbumData()

                // 后台保存缓存 + 预热
                viewModelScope.launch(Dispatchers.IO) {
                    saveCacheAndWarmup()
                }
            }
        }
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.endStage("MainViewModel初始化")
    }

    /**
     * 后台保存缓存 + 预热渲染
     */
    private suspend fun saveCacheAndWarmup() {
        try {
            val allAlbums = mediaContentManager.albums
            val allImages = mediaContentManager.allImages
            val allVideos = mediaContentManager.allVideos
            com.example.yumoflatimagemanager.startup.StartupCacheManager.saveAlbumsCache(allAlbums)
            com.example.yumoflatimagemanager.startup.StartupCacheManager.saveImagesCache(allImages + allVideos)
            updateAllTagStatistics()
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "保存缓存失败: ${e.message}")
        }
    }
    
    
    /**
     * 从缓存更新相册数据到UI
     */
    private fun updateAlbumsFromCache(cachedAlbums: List<Album>) {
        // 主要相册包含 MAIN 和 GROUPED 类型（分类相册不应被过滤掉）
        val mainAlbumsList = cachedAlbums.filter {
            it.type == com.example.yumoflatimagemanager.data.AlbumType.MAIN ||
            it.type == com.example.yumoflatimagemanager.data.AlbumType.GROUPED
        }
        val customAlbumsList = cachedAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.CUSTOM }

        // 更新相册管理器中的数据
        albumManager.setAlbumsData(mainAlbumsList, customAlbumsList, cachedAlbums)
        
        // 更新可观察的状态变量，触发UI重新渲染
        mainAlbums = mainAlbumsList
        customAlbums = customAlbumsList
        
        android.util.Log.d("MainViewModel", "相册数据已更新到UI，共${cachedAlbums.size}个相册，主要相册${mainAlbumsList.size}个，自定义相册${customAlbumsList.size}个")
        android.util.Log.d("MainViewModel", "状态变量更新 - mainAlbums: ${mainAlbums.size}, customAlbums: ${customAlbums.size}")
    }
    
    /**
     * 异步加载最新数据（不更新UI，用于有缓存的情况）
     */
    private suspend fun loadLatestDataAsyncWithoutUIUpdate() {
        try {
            // 在后台加载最新数据
            val allAlbums = mediaContentManager.albums
            val allImages = mediaContentManager.allImages
            val allVideos = mediaContentManager.allVideos
            
            // 分离主要相册和自定义相册
            val mainAlbumsList = allAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.MAIN }
            val customAlbumsList = allAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.CUSTOM }

            // 主要相册应用主要相册排序配置
            val mainAlbumsSortConfig = ConfigManager.readAlbumConfig().mainAlbumsSortConfig
            val sortedMainAlbums = sortAlbums(mainAlbumsList, mainAlbumsSortConfig)

            // 自定义相册应用用户选择的排序配置
            val sortConfig = ConfigManager.readAlbumConfig().albumsSortConfig
            val sortedCustomAlbums = sortAlbums(customAlbumsList, sortConfig)

            // 合并排序后的相册列表
            val sortedAlbums = sortedMainAlbums + sortedCustomAlbums
            
            // 只更新内部数据，不更新UI状态
            albumManager.setAlbumsData(sortedMainAlbums, sortedCustomAlbums, sortedAlbums)
            
            // 保存到缓存
            com.example.yumoflatimagemanager.startup.StartupCacheManager.saveAlbumsCache(sortedAlbums)
            com.example.yumoflatimagemanager.startup.StartupCacheManager.saveImagesCache(allImages + allVideos)
            
            // 更新标签统计
            updateAllTagStatistics()
            
            android.util.Log.d("MainViewModel", "最新数据加载完成（无UI更新）")
            
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "加载最新数据失败: ${e.message}")
        }
    }

    /**
     * 异步加载最新数据
     */
    private suspend fun loadLatestDataAsync() {
        try {
            // 在后台加载最新数据
            val allAlbums = mediaContentManager.albums
            val allImages = mediaContentManager.allImages
            val allVideos = mediaContentManager.allVideos
            
            // 分离主要相册和自定义相册
            val mainAlbumsList = allAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.MAIN }
            val customAlbumsList = allAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.CUSTOM }

            // 主要相册应用主要相册排序配置
            val mainAlbumsSortConfig = ConfigManager.readAlbumConfig().mainAlbumsSortConfig
            val sortedMainAlbums = sortAlbums(mainAlbumsList, mainAlbumsSortConfig)

            // 自定义相册应用用户选择的排序配置
            val sortConfig = ConfigManager.readAlbumConfig().albumsSortConfig
            val sortedCustomAlbums = sortAlbums(customAlbumsList, sortConfig)

            // 合并排序后的相册列表
            val sortedAlbums = sortedMainAlbums + sortedCustomAlbums
            
            // 更新UI
            withContext(Dispatchers.Main) {
                updateAlbumsFromCache(sortedAlbums)
            }
            
            // 保存到缓存
            com.example.yumoflatimagemanager.startup.StartupCacheManager.saveAlbumsCache(sortedAlbums)
            com.example.yumoflatimagemanager.startup.StartupCacheManager.saveImagesCache(allImages + allVideos)
            
            // 更新标签统计
            updateAllTagStatistics()
            
            android.util.Log.d("MainViewModel", "最新数据加载完成")
            
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "加载最新数据失败: ${e.message}")
        }
    }

    /**
     * 对相册列表进行排序
     */
    private fun sortAlbums(albums: List<Album>, sortConfig: SortConfig): List<Album> {
        return albums.sortedWith(Comparator<Album> { album1, album2 ->
            val comparison = when (sortConfig.type) {
                SortType.NAME -> {
                    val name1 = album1.name ?: ""
                    val name2 = album2.name ?: ""
                    naturalCompare(name1, name2)
                }
                SortType.MODIFY_TIME -> {
                    // 对于相册，我们使用相册的修改时间（这里简化为按名称排序）
                    val name1 = album1.name ?: ""
                    val name2 = album2.name ?: ""
                    naturalCompare(name1, name2)
                }
                SortType.IMAGE_COUNT -> {
                    album1.count.compareTo(album2.count)
                }
                else -> {
                    val name1 = album1.name ?: ""
                    val name2 = album2.name ?: ""
                    naturalCompare(name1, name2)
                }
            }
            
            // 根据排序方向调整比较结果
            if (sortConfig.direction == SortDirection.DESCENDING) -comparison else comparison
        })
    }

    /**
     * 加载相册数据
     */
    private fun loadAlbumData() {
        // 先加载私密相册内容
        val privateIds = com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(context)
        if (privateIds.isNotEmpty()) {
            mediaContentManager.loadPrivateContent(context, privateIds)
        } else if (mediaContentManager.privateAlbums.isNotEmpty()) {
            mediaContentManager.loadPrivateContent(context, emptyList())
        }
        // 刷新系统相册计数，包含私密相册项目
        mediaContentManager.refreshSystemAlbumCounts()

        // 获取所有相册（包含刚加载的私密相册）
        val allAlbums = mediaContentManager.albums + mediaContentManager.privateAlbums

        // 防御：媒体数据尚未加载完成时不创建错误状态
        if (allAlbums.isEmpty()) {
            android.util.Log.w("MainViewModel", "loadAlbumData: 相册列表为空，跳过本次更新")
            return
        }

        // 分离主要相册和自定义相册
        val mainAlbumsList = allAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.MAIN }
        val customAlbumsList = allAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.CUSTOM }

        // 主要相册应用用户选择的排序配置
        val mainAlbumsSortConfig = ConfigManager.readAlbumConfig().mainAlbumsSortConfig
        val sortedMainAlbums = sortAlbums(mainAlbumsList, mainAlbumsSortConfig).toMutableList()

        // 插入分类相册到主要相册列表，参与统一排序
        val groupedAlbumName = "分类相册"
        val config = ConfigManager.readAlbumConfig()
        val childIds = config.groupedAlbumChildIds
        val childAlbums = allAlbums.filter { it.id in childIds }
        val totalCount = mediaContentManager.getImagesByAlbumIds(childIds, com.example.yumoflatimagemanager.data.SortConfig()).size
        val firstChildCover = childAlbums.firstOrNull()?.coverUri

        val existingGrouped = sortedMainAlbums.find { it.type == AlbumType.GROUPED }
        if (existingGrouped == null) {
            val groupedAlbum = Album(
                id = "grouped",
                name = groupedAlbumName,
                coverImage = R.drawable.ic_launcher_foreground,
                coverUri = firstChildCover,
                count = totalCount,
                type = AlbumType.GROUPED,
                sortConfig = SortConfig()
            )
            sortedMainAlbums.add(groupedAlbum)
        }
        // 加入分类相册后重新排序
        val reSortedMainAlbums = sortAlbums(sortedMainAlbums, mainAlbumsSortConfig).toMutableList()

        // 自定义相册应用用户选择的排序配置
        val sortConfig = ConfigManager.readAlbumConfig().albumsSortConfig
        val sortedCustomAlbums = sortAlbums(customAlbumsList, sortConfig)

        // 合并排序后的相册列表
        val sortedAlbums = reSortedMainAlbums + sortedCustomAlbums

        // 更新相册管理器中的数据
        albumManager.setAlbumsData(reSortedMainAlbums, sortedCustomAlbums, sortedAlbums)

        // 更新UI状态变量，触发UI重新渲染
        mainAlbums = reSortedMainAlbums
        customAlbums = sortedCustomAlbums
        
        android.util.Log.d("MainViewModel", "loadAlbumData完成 - mainAlbums: ${mainAlbums.size}, customAlbums: ${customAlbums.size}")
        android.util.Log.d("MainViewModel", "主要相册保持默认排序，自定义相册应用用户排序配置")

        // 如果当前有选中的相册，重新加载该相册的图片
        selectedAlbum?.let {
            loadAlbumImages(it)
        }
    }

    /**
     * 异步加载所有媒体内容和相册数据
     */
    fun loadAllDataAsync() {
        viewModelScope.launch {
            // 在IO线程中异步加载媒体内容和私密相册内容
            withContext(Dispatchers.IO) {
                mediaContentManager.loadAllMedia()
                // 在IO线程预加载私密相册内容，避免loadAlbumData在主线程执行文件I/O
                val privateIds = com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(context)
                if (privateIds.isNotEmpty()) {
                    mediaContentManager.loadPrivateContent(context, privateIds)
                } else if (mediaContentManager.privateAlbums.isNotEmpty()) {
                    mediaContentManager.loadPrivateContent(context, emptyList())
                }
            }

            // 在主线程中更新UI数据（loadPrivateContent缓存已命中，不阻塞）
            withContext(Dispatchers.Main) {
                loadAlbumData()
            }
        }
    }
    
    /**
     * 加载指定相册的图片
     */
    fun loadAlbumImages(album: Album) {
        if (album.id.startsWith("tag_")) {
            loadTagAlbumImages(album)
            return
        }
        if (album.type == AlbumType.GROUPED) {
            loadGroupedAlbumImages(album)
            return
        }
        // 同化检查（切换相册时触发，防抖内部处理）
        com.example.yumoflatimagemanager.secure.SecureModeManager.requestAssimilation(context)
        val savedSortConfig = ConfigManager.readAlbumConfig().sortConfigs[album.id] ?: SortConfig()
        val sortConfig = if (savedSortConfig.type == SortType.RANDOM) {
            val globalRandomConfig = ConfigManager.readAlbumConfig().randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
            val albumRandomConfig = savedSortConfig.randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
            // 随机模式已改为全局配置（设置页），重新进入相册时整体同步，避免相册快照残留旧模式
            val mergedRandomConfig = albumRandomConfig.copy(
                mode = globalRandomConfig.mode,
                timeWindowHours = globalRandomConfig.timeWindowHours,
                similarityThreshold = globalRandomConfig.similarityThreshold,
                newImagePosition = globalRandomConfig.newImagePosition
            )
            savedSortConfig.copy(randomConfig = mergedRandomConfig)
        } else {
            savedSortConfig
        }
        
        // 根据当前屏幕方向获取该相册的网格列数配置
        updateGridColumnCountForOrientation(album)
        
        // 使用媒体内容管理器获取相册中的图片
        images = mediaContentManager.getImagesByAlbumId(album.id, sortConfig)
            .filter { it.id !in _pendingOperationImageIds }
        
        // 同步 selectedAlbum.sortConfig，确保 UI 排序菜单显示正确状态
        if (albumManager.selectedAlbum?.id == album.id) {
            albumManager.switchToAlbum(album.copy(sortConfig = sortConfig))
        }
        
        // 触发过滤更新，确保标签过滤状态应用到新相册的图片上
        triggerFilterUpdate()
    }

    /**
     * 加载分类相册的合并图片
     */
    private fun loadGroupedAlbumImages(album: Album) {
        val config = ConfigManager.readAlbumConfig()
        val childIds = config.groupedAlbumChildIds
        val savedSortConfig = config.sortConfigs[album.id] ?: SortConfig()
        val sortConfig = if (savedSortConfig.type == SortType.RANDOM) {
            val globalRandomConfig = config.randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
            val albumRandomConfig = savedSortConfig.randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
            // 随机模式已改为全局配置（设置页），重新进入相册时整体同步，避免相册快照残留旧模式
            val mergedRandomConfig = albumRandomConfig.copy(
                mode = globalRandomConfig.mode,
                timeWindowHours = globalRandomConfig.timeWindowHours,
                similarityThreshold = globalRandomConfig.similarityThreshold,
                newImagePosition = globalRandomConfig.newImagePosition
            )
            savedSortConfig.copy(randomConfig = mergedRandomConfig)
        } else {
            savedSortConfig
        }

        updateGridColumnCountForOrientation(album)

        images = if (childIds.isEmpty()) {
            emptyList()
        } else {
            mediaContentManager.getImagesByAlbumIds(childIds, sortConfig)
                .filter { it.id !in _pendingOperationImageIds }
        }

        if (albumManager.selectedAlbum?.id == album.id) {
            albumManager.switchToAlbum(album.copy(sortConfig = sortConfig))
        }

        triggerFilterUpdate()
    }

    /**
     * 触发随机排序的种子刷新（用户点击设置中的"重新随机排序"按钮时调用）
     */
    fun triggerRandomRefresh() {
        com.example.yumoflatimagemanager.media.MediaManager.triggerManualRefresh()
        selectedAlbum?.let { album ->
            val globalRandomConfig = ConfigManager.readAlbumConfig().randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
            val currentRandomConfig = album.sortConfig.randomConfig ?: com.example.yumoflatimagemanager.data.RandomConfig()
            // 随机模式已改为全局配置（设置页），刷新时整体同步，避免相册快照残留旧模式
            val mergedRandomConfig = currentRandomConfig.copy(
                mode = globalRandomConfig.mode,
                timeWindowHours = globalRandomConfig.timeWindowHours,
                similarityThreshold = globalRandomConfig.similarityThreshold,
                newImagePosition = globalRandomConfig.newImagePosition
            )
            val updatedConfig = album.sortConfig.copy(randomConfig = mergedRandomConfig)
            updateAlbumSortConfig(album, updatedConfig)
        }
        Toast.makeText(context, "已刷新随机排序", Toast.LENGTH_SHORT).show()
    }

    /**
     * 确保存储权限（特别是“管理所有文件”）满足文件操作需求
     */
    private fun ensureManageAllFilesPermissionForFileOps(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !PermissionsManager.isManageAllFilesGranted()) {
            viewModelScope.launch(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    "需要“管理所有文件”权限才能执行此操作，请在设置中授权",
                    Toast.LENGTH_LONG
                ).show()
                PermissionsManager.openManageAllFilesPermissionSettings(context)
            }
            return false
        }
        
        if (!PermissionsManager.hasRequiredPermissions(context)) {
            viewModelScope.launch(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    "存储权限不足，请授予后重试",
                    Toast.LENGTH_LONG
                ).show()
            }
            return false
        }
        
        return true
    }
    
    /**
     * 检查是否拥有所有必要的权限
     */
    fun hasRequiredPermissions(): Boolean {
        return PermissionsManager.hasRequiredPermissions(context)
    }
    
    /**
     * 请求媒体权限
     */
    fun requestPermission() {
        val permissions = PermissionsManager.getPermissionsToRequest(context)
        permissionLauncher.launch(permissions)
    }

    /**
     * 存储权限授予后的回调
     * 重新加载配置，避免默认值覆盖磁盘数据
     */
    fun onStoragePermissionGranted() {
        ConfigManager.clearCache()
        // 重新加载标签与网格配置到内存
        _tagViewModel.restoreAllTagStates()
        updateAlbumsGridColumnCountForOrientation()
        selectedAlbum?.let { updateGridColumnCountForOrientation(it) }
    }
    
    /**
     * 加载媒体数据
     */
    fun loadMediaData() {
        // 使用异步方式重新加载所有媒体内容，确保权限变更后能获取最新数据
        refreshMedia()
    }
    
    /**
     * 处理相册点击
     */
    fun onAlbumClick(album: Album) {
        // 分类相册：首次无配置时进入编辑页
        if (album.type == AlbumType.GROUPED) {
            val childIds = ConfigManager.readAlbumConfig().groupedAlbumChildIds
            if (childIds.isEmpty()) {
                screenManager.navigateToAlbumEdit()
                return
            }
        }

        // 只刷新选择模式状态，不刷新所有UI状态
        refreshManager.refreshSelectionMode()
        
        // 切换到相册详情屏幕
        screenManager.navigateToAlbumDetail()
        
        // 选中该相册
        albumManager.switchToAlbum(album)
        
        // 加载该相册的图片
        loadAlbumImages(album)
    }

    /**
     * 以标签相册模式打开标签
     * 设置该标签为唯一激活过滤，并切换到相册详情页
     */
    fun openTagAsAlbum(tagId: Long) = openTagAsAlbum(tagId, "")
    
    fun openTagAsAlbum(tagId: Long, tagName: String) {
        _tagViewModel.clearAllTagFilters()
        
        val savedSortConfig = ConfigManager.readAlbumConfig().sortConfigs["tag_$tagId"] ?: SortConfig()
        
        val tagAlbum = Album(
            id = "tag_$tagId",
            name = tagName,
            coverImage = R.drawable.ic_launcher_foreground,
            count = 0,
            type = AlbumType.CUSTOM,
            sortConfig = savedSortConfig
        )
        
        screenManager.navigateToAlbumDetail()
        albumManager.switchToAlbum(tagAlbum)
        images = emptyList()
        
        loadTagAlbumImages(tagAlbum)
    }
    
    private fun loadTagAlbumImages(album: Album) {
        viewModelScope.launch {
            val tagId = album.id.removePrefix("tag_").toLongOrNull() ?: return@launch
            val savedSortConfig = ConfigManager.readAlbumConfig().sortConfigs[album.id] ?: SortConfig()
            val sortConfig = if (savedSortConfig.type == SortType.RANDOM) {
                savedSortConfig.copy(randomConfig = ConfigManager.readAlbumConfig().randomConfig)
            } else {
                savedSortConfig
            }
            
            updateGridColumnCountForOrientation(album)
            
            // 异步获取标签及其后代的媒体路径
            val descendantIds = withContext(Dispatchers.IO) { tagRepo.getDescendantTagIds(tagId) }
            val allIds = listOf(tagId) + descendantIds
            val mediaPaths = withContext(Dispatchers.IO) { tagRepo.getMediaPathsByAnyTag(allIds) }
            
            val allMedia = mediaContentManager.allImages + mediaContentManager.allVideos
            val pathSet = mediaPaths.toHashSet()
            val filtered = allMedia.filter { it.uri.toString() in pathSet }
            
            images = com.example.yumoflatimagemanager.media.MediaManager.sortImages(filtered, sortConfig)
                .filter { it.id !in _pendingOperationImageIds }
            
            // 更新相册计数和排序配置
            if (albumManager.selectedAlbum?.id == album.id) {
                albumManager.switchToAlbum(album.copy(
                    count = images.size,
                    name = album.name.ifBlank {
                        runCatching { kotlinx.coroutines.runBlocking(Dispatchers.IO) { tagRepo.getTagById(tagId) }?.name ?: "" }.getOrDefault("")
                    },
                    sortConfig = sortConfig
                ))
            }
        }
    }

    /**
     * 获取标签相册的图片列表（无副作用，供 TagVirtualAlbumScreen 使用）
     *
     * 与网格标签筛选**统一设计**：直接复用三段式匹配（地址含大小复核 → 大小预筛 → 内容身份），
     * 保证"点开虚拟相册"和"打开标签过滤"看到同一批图；地址变化（安全模式/换机）由身份兜底。
     * 基础列表在安全模式开启时并入私密图（与主网格筛选范围一致）。
     */
    suspend fun getTagAlbumImages(
        tagId: Long,
        sortConfig: SortConfig = ConfigManager.readAlbumConfig().sortConfigs["tag_$tagId"] ?: SortConfig()
    ): List<ImageItem> = withContext(Dispatchers.IO) {
        val secureMode = runCatching { secureModeManager.isSecureModeEnabled(context) }.getOrDefault(false)
        val base = mediaContentManager.allImages + mediaContentManager.allVideos +
            (if (secureMode) mediaContentManager.allPrivateImages else emptyList())
        val matched = computeFilteredImages(base, setOf(tagId), emptySet())
        com.example.yumoflatimagemanager.media.MediaManager.sortImages(matched, sortConfig)
    }

    /**
     * 处理图片点击
     */
    fun onImageClick(image: ImageItem) {
        if (isSelectionMode) {
            // 选择模式下，点击图片切换选择状态
            selectionManager.selectImage(image)
        } else {
            // 非选择模式下，图片查看功能已移至UI层处理
        }
    }
    
    /**
     * 处理图片长按
     */
    fun onImageLongClick(image: ImageItem): Boolean {
        if (!isSelectionMode) {
            // 非选择模式下，长按图片进入选择模式并选中当前项
            selectionManager.toggleSelectionMode()
            // 立即选中当前项，作为锚点
            selectionManager.selectImage(image)
        }
        return true
    }
    
    /**
     * 处理图片滑动选择
     */
    fun onImageDragSelect(imagesToSelect: List<ImageItem>) {
        // 直接同步选中列表到外部的SelectionManager，避免调用selectImages的复杂逻辑
        // 这样可以确保单击操作的结果正确同步，不会被selectImages的条件判断干扰
        if (isSelectionMode) {
            // 直接设置选中列表，不通过selectImages方法
            val currentSelected = selectionManager.selectedImages.toMutableList()
            currentSelected.clear()
            currentSelected.addAll(imagesToSelect)
            selectionManager.selectedImages = currentSelected
        }
    }
    
    /**
     * 切换选择模式
     */
    fun toggleSelectionMode() {
        selectionManager.toggleSelectionMode()
    }
    
    /**
     * 全选或取消全选图片
     */
    fun selectAllImages() {
        selectionManager.selectAllImages(filteredImages)
    }
    
    /**
     * 处理相册点击
     */
    fun onAlbumSelect(album: Album) {
        if (isSelectionMode) {
            // 选择模式下，点击相册切换选择状态
            selectionManager.selectAlbum(album)
        }
    }
    
    /**
     * 处理相册长按
     */
    fun onAlbumLongClick(album: Album): Boolean {
        if (!isSelectionMode) {
            // 非选择模式下，长按相册进入选择模式
            selectionManager.toggleSelectionMode()
            selectionManager.selectAlbum(album)
        }
        return true
    }
    
    /**
     * 全选或取消全选相册
     */
    fun selectAllAlbums() {
        val allAlbums = mergedAlbums
        selectionManager.selectAllAlbums(allAlbums)
    }
    
    /**
     * 检查相册是否被选中
     */
    fun isAlbumSelected(album: Album): Boolean {
        return selectionManager.isAlbumSelected(album)
    }
    
    /**
     * 获取选中的相册列表
     */
    val selectedAlbums: List<Album>
        get() = selectionManager.selectedAlbums
        
    /**
     * 获取选中的相册列表（用于AlbumsScreen）
     */
    fun getSelectedAlbumsList(): List<Album> {
        return selectedAlbums
    }
    
    /**
     * 切换选中相册的隐私状态
     */
    /**
     * 智能查找相册路径，支持公/私两种文件夹名
     * 优先查 MediaStore，再直接查文件系统
     */
    private fun smartFindAlbumPath(albumId: String): String? {
        // 1. 用原始 ID 查
        getAlbumRealPath(albumId)?.let { return it }
        // 2. 用 . 前缀查（私密文件夹名）
        getAlbumRealPath(".${albumId}")?.let { return it }
        // 3. 直接按文件系统查
        val baseStorage = com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(context).absolutePath
        listOf(albumId, ".${albumId}").forEach { name ->
            val file = File("$baseStorage/$name")
            if (file.exists() && file.isDirectory) return file.absolutePath
        }
        return null
    }

    fun toggleSelectedAlbumsPrivacy() {
        viewModelScope.launch {
            val selectedAlbums = selectionManager.selectedAlbums
            
            // 过滤掉系统相册和主要相册，只处理自定义相册
            val nonSystemAlbums = selectedAlbums.filter { 
                it.type != AlbumType.MAIN && it.type != AlbumType.SYSTEM
            }
            
            if (nonSystemAlbums.isEmpty()) return@launch
            
            // 检查所有选中相册的隐私状态
            val allPrivate = nonSystemAlbums.all { album -> 
                secureModeManager.isAlbumPrivate(context, album.id)
            }
            
            // 检查安全模式是否启用
            val isSecureModeEnabled = secureModeManager.isSecureModeEnabled(context)

            // ── 挂起 Observer，避免批量改名触发大量重载 ──
            mediaContentManager.suspendReload = true
            
            try {
                var successCount = 0
                var failureCount = 0
                val skippedCount = 0
                
                // 定义变量用于存储包含子文件夹的相册，以便在withContext块外部访问
                var albumsWithSubfolders = emptyList<Pair<Album, String>>()
                
                withContext(Dispatchers.IO) {
                    // 根据当前状态决定是设为私密还是取消私密
                    if (allPrivate) {
                        // ── 取消私密 ──
                        nonSystemAlbums.forEach { album -> 
                            // 智能查找路径（同时尝试 albumId 和 .albumId，以及文件系统）
                            val albumPath = smartFindAlbumPath(album.id)
                            
                            if (albumPath != null) {
                                val folderExists = java.io.File(albumPath).exists()
                                
                                if (!folderExists) {
                                    // 文件夹已被删除 → 仅从配置移除，不报错
                                    secureModeManager.removePrivateAlbum(context, album.id)
                                    successCount++
                                    ando.file.core.FileLogger.i("Album folder deleted, removed from private list: ${album.id}")
                                    return@forEach
                                }
                                
                                // 文件夹存在 → 执行公开操作
                                var operationSuccess = true
                                if (isSecureModeEnabled) {
                                    operationSuccess = secureModeManager.makeAlbumPublic(context, albumPath)
                                }
                                
                                if (operationSuccess) {
                                    secureModeManager.removePrivateAlbum(context, album.id)
                                    successCount++
                                } else {
                                    // 公开失败（如重命名冲突等）→ 仍然清理配置，避免卡死
                                    ando.file.core.FileLogger.w("makeAlbumPublic failed for $albumPath, still removing from private list")
                                    secureModeManager.removePrivateAlbum(context, album.id)
                                    successCount++
                                }
                            } else {
                                // 路径完全找不到 → 仅从配置移除，不报错
                                secureModeManager.removePrivateAlbum(context, album.id)
                                successCount++
                                ando.file.core.FileLogger.i("Album path not found, removed from private list: ${album.id}")
                            }
                        }
                    } else {
                        // ── 设为私密 ──
                        val localAlbumsWithSubfolders = mutableListOf<Pair<Album, String>>()
                        val albumsWithoutSubfolders = mutableListOf<Pair<Album, String>>()
                        
                        nonSystemAlbums.forEach { album -> 
                            val allAlbumPaths = AlbumPathManager.getAllAlbumRealPaths(context, album.id)
                            
                            if (allAlbumPaths.isEmpty()) {
                                // 找不到路径 → 可能是空文件夹或被删 → 仅记录到配置，跳过文件操作
                                secureModeManager.addPrivateAlbum(context, album.id)
                                successCount++
                                ando.file.core.FileLogger.i("No media paths for album ${album.id}, added to private list directly")
                            } else {
                                var albumHadMedia = false
                                allAlbumPaths.forEach { albumPath -> 
                                    if (secureModeManager.containsMediaFiles(albumPath)) {
                                        albumHadMedia = true
                                        if (secureModeManager.containsSubFolders(albumPath)) {
                                            localAlbumsWithSubfolders.add(Pair(album, albumPath))
                                        } else {
                                            albumsWithoutSubfolders.add(Pair(album, albumPath))
                                        }
                                    }
                                }
                                // 路径存在但没有媒体文件 → 直接加配置
                                if (!albumHadMedia) {
                                    secureModeManager.addPrivateAlbum(context, album.id)
                                    successCount++
                                    ando.file.core.FileLogger.i("Album ${album.id} has no media files, added to private list directly")
                                }
                            }
                        }
                        
                        albumsWithSubfolders = localAlbumsWithSubfolders
                        
                        // 处理无子文件夹的相册
                        albumsWithoutSubfolders.forEach { (album, albumPath) -> 
                            var operationSuccess = true
                            if (isSecureModeEnabled) {
                                operationSuccess = secureModeManager.makeAlbumPrivate(context, albumPath)
                            }
                            
                            if (operationSuccess) {
                                secureModeManager.addPrivateAlbum(context, album.id)
                                successCount++
                            } else {
                                failureCount++
                            }
                        }
                        
                        // 有子文件夹 → 弹确认框
                        if (localAlbumsWithSubfolders.isNotEmpty()) {
                            val albumsInfo = localAlbumsWithSubfolders.map { (album, albumPath) ->
                                val subFolders = secureModeManager.getSubFolders(albumPath)
                                com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo(
                                    albumName = album.name,
                                    subFolders = subFolders
                                )
                            }
                            
                            withContext(Dispatchers.Main) {
                                showPrivateAlbumConfirmDialog(albumsInfo) { 
                                    viewModelScope.launch(Dispatchers.IO) {
                                        try {
                                            var innerSuccessCount = 0
                                            var innerFailureCount = 0
                                            
                                            localAlbumsWithSubfolders.forEach { (album, albumPath) ->
                                                var operationSuccess = true
                                                if (isSecureModeEnabled) {
                                                    operationSuccess = secureModeManager.makeAlbumPrivate(context, albumPath)
                                                }
                                                
                                                if (operationSuccess) {
                                                    secureModeManager.addPrivateAlbum(context, album.id)
                                                    innerSuccessCount++
                                                } else {
                                                    innerFailureCount++
                                                }
                                            }
                                            
                                            withContext(Dispatchers.IO) {
                                                mediaContentManager.loadAllMedia()
                                            }
                                            withContext(Dispatchers.Main) {
                                                mediaContentManager.suspendReload = false
                                                loadAlbumData()
                                                selectionManager.clearSelection()
                                                selectionManager.toggleSelectionMode()
                                                
                                                successCount += innerSuccessCount
                                                failureCount += innerFailureCount
                                                
                                                showToggleResult(allPrivate, successCount, failureCount)
                                            }
                                        } catch (e: Exception) {
                                            ando.file.core.FileLogger.e("Error making albums private: ${e.message}")
                                            withContext(Dispatchers.Main) {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    "操作失败：${e.message ?: "未知错误"}",
                                                    android.widget.Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            // 无子文件夹 → 直接收尾
                            mediaContentManager.loadAllMedia()
                            withContext(Dispatchers.Main) {
                                mediaContentManager.suspendReload = false
                                loadAlbumData()
                                selectionManager.clearSelection()
                                selectionManager.toggleSelectionMode()
                                showToggleResult(allPrivate, successCount, failureCount)
                            }
                        }
                    }
                }
                
                // 外层 UI 刷新（由无子文件夹 or 公开分支进入）
                if (allPrivate || albumsWithSubfolders.isEmpty()) {
                    withContext(Dispatchers.IO) {
                        mediaContentManager.loadAllMedia()
                    }
                    withContext(Dispatchers.Main) {
                        mediaContentManager.suspendReload = false
                        loadAlbumData()
                        selectionManager.clearSelection()
                        selectionManager.toggleSelectionMode()
                        showToggleResult(allPrivate, successCount, failureCount)
                    }
                }
            } catch (e: Exception) {
                mediaContentManager.suspendReload = false
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        "设置失败：${e.message ?: "未知错误"}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
    
    /**
     * 显示隐私切换结果 Toast
     */
    private fun showToggleResult(allPrivate: Boolean, successCount: Int, failureCount: Int) {
        if (failureCount > 0) {
            android.widget.Toast.makeText(
                context,
                "操作部分失败：成功${successCount}个，失败${failureCount}个",
                android.widget.Toast.LENGTH_LONG
            ).show()
        } else if (successCount > 0) {
            val message = if (allPrivate) {
                "成功公开${successCount}个相册"
            } else {
                "成功设置${successCount}个相册为私密"
            }
            android.widget.Toast.makeText(
                context,
                message,
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }
    
    /**
     * 移动选中的图片
     */
    fun moveSelectedImages(targetAlbum: Album) {
        val selectedImages = selectionManager.selectedImages
        if (selectedImages.isEmpty()) {
            uiStateManager.hideMoveDialog()
            return
        }
        
        // 隐藏对话框
        uiStateManager.hideMoveDialog()
        
        // 在后台执行移动操作
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 根据相册类型确定目标路径
                val targetPath = when (targetAlbum.type) {
                    com.example.yumoflatimagemanager.data.AlbumType.MAIN -> {
                        when (targetAlbum.id) {
                            "all" -> com.example.yumoflatimagemanager.utils.StoragePathCompat.getPublicDirectory(context, android.os.Environment.DIRECTORY_PICTURES).absolutePath
                            "video" -> com.example.yumoflatimagemanager.utils.StoragePathCompat.getPublicDirectory(context, android.os.Environment.DIRECTORY_MOVIES).absolutePath
                            "camera" -> com.example.yumoflatimagemanager.utils.StoragePathCompat.getPublicDirectory(context, android.os.Environment.DIRECTORY_DCIM).absolutePath + "/Camera"
                            "screenshot" -> com.example.yumoflatimagemanager.utils.StoragePathCompat.getPublicDirectory(context, android.os.Environment.DIRECTORY_PICTURES).absolutePath + "/Screenshots"
                            else -> com.example.yumoflatimagemanager.utils.StoragePathCompat.getPublicDirectory(context, android.os.Environment.DIRECTORY_PICTURES).absolutePath
                        }
                    }
                    com.example.yumoflatimagemanager.data.AlbumType.CUSTOM -> {
                        val folderName = if (targetAlbum.isPrivate) ".${targetAlbum.name}" else targetAlbum.name
                        com.example.yumoflatimagemanager.utils.StoragePathCompat.getPublicDirectory(context, android.os.Environment.DIRECTORY_PICTURES).absolutePath + "/" + folderName
                    }
                    com.example.yumoflatimagemanager.data.AlbumType.SYSTEM -> {
                        com.example.yumoflatimagemanager.utils.StoragePathCompat.getPublicDirectory(context, android.os.Environment.DIRECTORY_PICTURES).absolutePath
                    }
                    com.example.yumoflatimagemanager.data.AlbumType.GROUPED -> {
                        com.example.yumoflatimagemanager.utils.StoragePathCompat.getPublicDirectory(context, android.os.Environment.DIRECTORY_PICTURES).absolutePath
                    }
                }
                
                com.example.yumoflatimagemanager.media.FileOperationManager.moveFilesToAlbum(
                    context = context,
                    images = selectedImages,
                    targetAlbumPath = targetPath,
                    callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {
                            // 静默执行，不更新UI
                        }
                        
                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {
                            if (result.success) {
                                // 记录已移动的图片文件名（移动后不变）
                                viewModelScope.launch(Dispatchers.Main) {
                                    selectedImages.forEach { image ->
                                        addMovedImageName(image.name ?: "")
                                    }
                                }
                                
                                // 同步更新标签中存储的图片位置信息
                                viewModelScope.launch(Dispatchers.IO) {
                                    try {
                                        selectedImages.forEach { image ->
                                            // 更新该图片在标签中的路径信息
                                            val newPath = targetPath + "/" + (image.name ?: "unknown")
                                            tagRepo.updateMediaPath(image.uri.toString(), newPath)
                                        }
                                    } catch (e: Exception) {
                                        e.printStackTrace()
                                    }
                                }
                                
                                // 立即从当前视图移除，用户马上看到图片消失，不等 refreshMedia
                                removeImagesFromView(selectedImages.map { it.id }.toSet())
                                
                                // 后台刷新以保证数据最终一致
                                refreshMedia()
                                
                                // 刷新标签统计信息
                                updateAllTagStatistics()
                                
                                // 清除选中状态并退出选择模式
        selectionManager.clearSelection()
        selectionManager.toggleSelectionMode()
                                
                                // 显示成功提示
                                viewModelScope.launch(Dispatchers.Main) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "已移动${selectedImages.size}张图片到${targetAlbum.name}",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            } else {
                                // 显示失败提示
                                viewModelScope.launch(Dispatchers.Main) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "移动操作失败: ${result.message}",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                // 显示异常提示
                viewModelScope.launch(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        "移动操作失败: ${e.message}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
    
    /**
     * 显示删除确认对话框
     */
    fun showDeleteConfirmDialog() {
        val selectedCount = selectionManager.selectedImages.size
        deleteConfirmMessage = "确定要删除选中的 $selectedCount 个文件吗？\n\n删除的文件将移动到回收站，可以在系统相册的\"最近删除\"中恢复。"
        showDeleteConfirmDialog = true
    }
    
    /**
     * 隐藏删除确认对话框
     */
    fun hideDeleteConfirmDialog() {
        showDeleteConfirmDialog = false
    }
    
    /**
     * 显示私有相册确认对话框
     */
    private fun showPrivateAlbumConfirmDialog(albumsInfo: List<com.example.yumoflatimagemanager.ui.components.AlbumSubFoldersInfo>, onConfirm: () -> Unit) {
        _privateAlbumConfirmAlbumsInfo = albumsInfo
        _privateAlbumConfirmAction = onConfirm
        showPrivateAlbumConfirmDialog = true
    }
    
    /**
     * 隐藏私有相册确认对话框
     */
    fun hidePrivateAlbumConfirmDialog() {
        showPrivateAlbumConfirmDialog = false
        _privateAlbumConfirmAction = null
    }
    
    /**
     * 确认删除选中的图片
     */
    fun confirmDeleteSelectedImages() {
        val selectedImages = selectionManager.selectedImages
        if (selectedImages.isEmpty()) {
            hideDeleteConfirmDialog()
            return
        }
        
        hideDeleteConfirmDialog()
        
        // 立即退出多选模式并隐藏要删除的图片
        val imagesToDelete = selectedImages.toList() // 保存要删除的图片列表
        
        // 先缓存已删除图片的信息（缩略图 + 哈希 + 标签关联）— 必须在文件删除前完成
        runBlocking(Dispatchers.IO) {
            cacheDeletedImages(imagesToDelete)
        }
        
        // 清理 Coil 缓存，避免删除后显示错误的缓存图片
        viewModelScope.launch(Dispatchers.Main) {
            try {
                val imageLoader = coil.ImageLoader(context)
                imagesToDelete.forEach { image ->
                    // 清理内存缓存
                    imageLoader.memoryCache?.remove(coil.memory.MemoryCache.Key(image.uri.toString()))
                    // 清理磁盘缓存（通过多种可能的缓存键）
                    val sizes = listOf(150, 160, 180, 200, 250, 300, 400)
                    sizes.forEach { size ->
                        imageLoader.memoryCache?.remove(coil.memory.MemoryCache.Key("${image.uri}_${size}"))
                        imageLoader.diskCache?.remove("${image.uri}_${size}")
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        
        selectionManager.clearSelection() // 清除选中状态
        selectionManager.toggleSelectionMode() // 退出选择模式
        
        // 从当前图片列表中移除要删除的图片，实现立即隐藏效果
        val currentImages = images.toMutableList()
        currentImages.removeAll { image -> 
            imagesToDelete.any { toDelete -> toDelete.uri == image.uri }
        }
        images = currentImages
        
        // 触发过滤更新，确保删除后的图片列表正确应用标签过滤
        triggerFilterUpdate()
        
        // 在后台默默执行删除操作
        viewModelScope.launch(Dispatchers.IO) {
            try {
                    com.example.yumoflatimagemanager.media.FileOperationManager.deleteFiles(
                        context = context,
                    images = imagesToDelete,
                        callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                            override fun onProgress(current: Int, total: Int, fileName: String) {
                            // 静默执行，不更新UI
                            }
                            
                            override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {
                            // 删除完成后刷新媒体内容和标签统计
                                if (result.success) {
                                // 注意：不再自动删除标签关联，用户可在“标签回收站”中手动管理
                                
                                // 刷新媒体内容（包括标签同步）
                                refreshMedia()
                                
                                // 刷新标签统计信息
                                updateAllTagStatistics()
                                
                                // 在主线程显示删除成功提示
                                viewModelScope.launch(Dispatchers.Main) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "已删除${imagesToDelete.size}张图片",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            } else {
                                // 删除失败，重新加载媒体内容恢复图片显示
                                refreshMedia()
                                
                                // 在主线程显示删除失败提示
                                viewModelScope.launch(Dispatchers.Main) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "删除操作失败: ${result.message}",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                // 删除异常，重新加载媒体内容恢复图片显示
                refreshMedia()
                
                // 在主线程显示异常提示
                viewModelScope.launch(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        "删除操作失败: ${e.message}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
    
    /**
     * 删除选中的图片（旧方法，保留兼容性）
     */
    fun deleteSelectedImages() {
        showDeleteConfirmDialog()
    }

    // 相册详情：显示移动/复制选择对话框
    fun showMoveDialog() {
        uiStateManager.showMoveDialog()
    }
    
    /**
     * 删除选中的相册
     */
    fun deleteSelectedAlbums() {
        // 获取选中的相册
        val selectedAlbums = selectionManager.selectedAlbums
        
        // 删除每个选中的相册
        selectedAlbums.forEach {
            albumManager.deleteAlbum(it)
        }
        
        // 清除选中状态
        selectionManager.clearSelection()
        selectionManager.toggleSelectionMode()
        
        // 刷新相册列表
        loadAlbumData()
    }
    
    /**
     * 创建新相册
     */
    fun createNewAlbum(name: String) {
        albumManager.createAlbum(name)
        uiStateManager.hideCreateAlbumDialog()
    }
    
    /**
     * 检查是否可以重命名选中的相册
     * 条件：只选中了一个相册，且不是主要相册
     */
    fun canRenameSelectedAlbum(): Boolean {
        val selectedAlbums = selectionManager.selectedAlbums
        // 只选中了一个相册，且不是主要相册
        return selectedAlbums.size == 1 && selectedAlbums[0].type == com.example.yumoflatimagemanager.data.AlbumType.CUSTOM
    }
    
    /**
     * 获取选中的自定义相册（如果有且只有一个）
     */
    fun getSingleSelectedCustomAlbum(): Album? {
        val selectedAlbums = selectionManager.selectedAlbums
        if (selectedAlbums.size == 1 && selectedAlbums[0].type == com.example.yumoflatimagemanager.data.AlbumType.CUSTOM) {
            return selectedAlbums[0]
        }
        return null
    }

    /**
     * 获取相册在系统中的实际详细路径
     * @param albumId 相册ID，通常是文件夹名称或路径
     * @return 相册的实际系统路径，如果无法获取则返回null
     */
    fun getAlbumRealPath(albumId: String): String? {
        return AlbumPathManager.getAlbumRealPath(context, albumId)
    }

    /**
     * 验证相册路径是否有效
     * @param path 要验证的路径
     * @return 路径是否有效
     */
    fun isValidAlbumPath(path: String?): Boolean {
        return AlbumPathManager.isValidAlbumPath(path)
    }

    /**
     * 格式化相册路径，确保路径格式一致
     * @param path 要格式化的路径
     * @return 格式化后的路径
     */
    fun formatAlbumPath(path: String?): String? {
        return AlbumPathManager.formatAlbumPath(path)
    }

    /**
     * 从路径中提取相册的显示名称
     * @param path 相册路径
     * @return 相册的显示名称
     */
    fun getAlbumDisplayNameFromPath(path: String?): String {
        return AlbumPathManager.getAlbumDisplayNameFromPath(path)
    }
    
    /**
     * 重命名相册
     * @param album 要重命名的相册
     * @param newName 新的相册名称
     * @return 是否重命名成功
     */
    fun renameAlbum(album: Album, newName: String): Boolean {
        if (album.type != com.example.yumoflatimagemanager.data.AlbumType.CUSTOM) {
            return false
        }
        
        if (!ensureManageAllFilesPermissionForFileOps()) {
            return false
        }

        // 获取相册的实际文件系统路径
        val albumPath = getAlbumRealPath(album.id)

        // 如果无法获取相册路径，无法执行实际重命名
        if (albumPath == null) {
            return false
        }

        // 保存原始相册名称，用于可能的恢复操作
        val originalName = album.name
        val originalId = album.id

        // 立即更新UI - 先显示新名称，提高用户体验
        val appRenamed = albumManager.renameAlbum(album, newName)

        if (appRenamed) {
            // 清除选中状态
            selectionManager.clearSelection()
            selectionManager.toggleSelectionMode()

            // 在后台线程执行文件系统重命名和媒体库扫描
            viewModelScope.launch {
                try {
                    // 执行实际的文件系统重命名操作
                    val fileSystemRenamed = FileRenameManager.renameFolder(context, albumPath, newName)

                    if (!fileSystemRenamed) {
                        // 文件系统重命名失败，恢复原来的相册名称
                        withContext(Dispatchers.Main) {
                            // 创建一个临时相册对象用于恢复名称
                            val tempAlbum = Album(
                                id = originalId,
                                name = originalName,
                                coverImage = album.coverImage,
                                coverUri = album.coverUri,
                                count = album.count,
                                type = album.type,
                                sortConfig = album.sortConfig
                            )
                            albumManager.renameAlbum(tempAlbum, originalName) // 恢复原来的名称
                            loadAlbumData() // 重新加载相册数据
                        }
                    } else {
                        // 文件系统重命名成功，使用防抖异步更新媒体内容
                        withContext(Dispatchers.Main) {
                            mediaContentManager.loadAllMediaAsync()
                        }
                    }
                } catch (e: Exception) {
                    // 处理可能的异常，恢复原来的相册名称
                    withContext(Dispatchers.Main) {
                        // 创建一个临时相册对象用于恢复名称
                        val tempAlbum = Album(
                            id = originalId,
                            name = originalName,
                            coverImage = album.coverImage,
                            coverUri = album.coverUri,
                            count = album.count,
                            type = album.type,
                            sortConfig = album.sortConfig
                        )
                        albumManager.renameAlbum(tempAlbum, originalName) // 恢复原来的名称
                        loadAlbumData() // 重新加载相册数据
                    }
                }
            }
        }

        return appRenamed
    }
    
    /**
     * 检查是否可以编辑选中的相册（选中单个分类相册）
     */
    fun canEditSelectedAlbum(): Boolean {
        val selectedAlbums = selectionManager.selectedAlbums
        return selectedAlbums.size == 1 && selectedAlbums[0].type == AlbumType.GROUPED
    }

    /**
     * 保存分类相册的子相册ID列表
     */
    fun saveGroupedAlbumChildIds(ids: List<String>) {
        val config = ConfigManager.readAlbumConfig()
        config.groupedAlbumChildIds.clear()
        config.groupedAlbumChildIds.addAll(ids)
        ConfigManager.writeAlbumConfig(config)
        loadAlbumData()
        android.widget.Toast.makeText(context, "分类相册已保存", android.widget.Toast.LENGTH_SHORT).show()
    }

    /**
     * 读取分类相册的子相册ID列表
     */
    fun getGroupedAlbumChildIds(): List<String> {
        return ConfigManager.readAlbumConfig().groupedAlbumChildIds.toList()
    }

    /**
     * 更新相册排序配置
     */
    fun updateAlbumSortConfig(album: Album, sortConfig: SortConfig) {
        // 更新相册的排序配置
        val updatedAlbum = albumManager.updateAlbumSortConfig(album, sortConfig)
        
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 更新相册排序配置
        albumConfig.sortConfigs[album.id] = sortConfig
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
        
        // 清除过滤缓存，确保排序变更后重新计算
        lastFilterState = ""
        
        // 重新加载相册图片
        loadAlbumImages(updatedAlbum)

        // 排序变更后，重新计算相册封面并更新主界面
        recomputeAlbumCover(album, sortConfig)
    }

    /**
     * 排序变更时重新计算相册封面并更新主界面
     */
    private fun recomputeAlbumCover(album: Album, sortConfig: SortConfig) {
        viewModelScope.launch {
            val newCoverUri = withContext(Dispatchers.IO) {
                try {
                    when {
                        album.id.startsWith("tag_") -> {
                            val tagId = album.id.removePrefix("tag_").toLongOrNull()
                            if (tagId != null) getFirstMediaUriForTag(tagId, sortConfig) else null
                        }
                        album.type == AlbumType.GROUPED -> {
                            val config = ConfigManager.readAlbumConfig()
                            val childIds = config.groupedAlbumChildIds
                            val childAlbums = mediaContentManager.albums.filter { it.id in childIds }
                            val allChildMedia = mutableListOf<com.example.yumoflatimagemanager.data.ImageItem>()
                            for (child in childAlbums) {
                                allChildMedia.addAll(mediaContentManager.getImagesByAlbumId(child.id, sortConfig))
                            }
                            com.example.yumoflatimagemanager.media.MediaCoverHelper.getBestCoverFromMediaList(
                                context, allChildMedia, sortConfig
                            ).first
                        }
                        else -> {
                            val images = mediaContentManager.getImagesByAlbumId(album.id, sortConfig)
                            com.example.yumoflatimagemanager.media.MediaCoverHelper.getBestCoverFromMediaList(
                                context, images, sortConfig
                            ).first
                        }
                    }
                } catch (e: Exception) {
                    null
                }
            }

            if (newCoverUri != null) {
                if (album.id.startsWith("tag_")) {
                    val tagId = album.id.removePrefix("tag_").toLongOrNull()
                    if (tagId != null) {
                        tagCoverUris = tagCoverUris + (tagId to newCoverUri)
                        val cfg = ConfigManager.readAlbumConfig()
                        cfg.tagCoverUris[album.id] = newCoverUri.toString()
                        ConfigManager.writeAlbumConfig(cfg)
                    }
                } else {
                    when (album.type) {
                        AlbumType.MAIN, AlbumType.GROUPED -> {
                            mainAlbums = mainAlbums.map {
                                if (it.id == album.id) it.copy(coverUri = newCoverUri) else it
                            }
                        }
                        else -> {
                            customAlbums = customAlbums.map {
                                if (it.id == album.id) it.copy(coverUri = newCoverUri) else it
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 更新虚拟相册（标签相册）的排序封面缓存
     * 供 TagVirtualAlbumScreen 排序变更时调用
     */
    fun updateVirtualAlbumCover(tagId: Long, sortConfig: SortConfig) {
        viewModelScope.launch {
            val newCoverUri = withContext(Dispatchers.IO) {
                try {
                    getFirstMediaUriForTag(tagId, sortConfig)
                } catch (e: Exception) { null }
            }
            if (newCoverUri != null) {
                tagCoverUris = tagCoverUris + (tagId to newCoverUri)
                val albumConfig = ConfigManager.readAlbumConfig()
                albumConfig.tagCoverUris["tag_$tagId"] = newCoverUri.toString()
                ConfigManager.writeAlbumConfig(albumConfig)
            }
        }
    }

    /**
     * 设置相册列表的排序配置
     */
    fun setAlbumsSortConfig(sortConfig: SortConfig) {
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 更新相册列表排序配置
        albumConfig.albumsSortConfig = sortConfig
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
        
        // 重新加载相册数据以应用排序
        loadAlbumData()
    }
    
    /**
     * 更新主要相册排序配置
     */
    fun updateMainAlbumsSortConfig(sortConfig: SortConfig) {
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 更新主要相册排序配置
        albumConfig.mainAlbumsSortConfig = sortConfig
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
        
        // 重新加载相册数据以应用排序
        loadAlbumData()
    }
    
    /**
     * 更新我的相册排序配置
     */
    fun updateAlbumsSortConfig(sortConfig: SortConfig) {
        setAlbumsSortConfig(sortConfig)
    }
    
    /**
     * 更新相册网格列数配置
     */
    fun updateAlbumGridColumns(album: Album, columns: Int) {
        // 确保列数在有效范围内
        val validColumns = columns.coerceIn(2, 8)
        
        // 更新当前网格列数
        gridColumnCount = validColumns
        
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        // 获取或创建该相册的网格列数配置
        val currentGridColumns = albumConfig.gridColumns[album.id] 
            ?: com.example.yumoflatimagemanager.data.OrientationGridColumns()
        
        // 根据当前屏幕方向更新对应的列数
        val orientation = getCurrentOrientation()
        when (orientation) {
            android.content.res.Configuration.ORIENTATION_LANDSCAPE -> {
                currentGridColumns.landscape = validColumns
            }
            else -> {
                currentGridColumns.portrait = validColumns
            }
        }
        
        // 更新相册网格列数配置
        albumConfig.gridColumns[album.id] = currentGridColumns
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
        
        // 强制重新加载相册图片，以适应新的网格列数
        loadAlbumImages(album)
    }
    
    /**
     * 更新主页面相册列表网格列数配置
     */
    fun updateAlbumsGridColumns(columns: Int) {
        // 确保列数在有效范围内
        val validColumns = columns.coerceIn(2, 8)
        
        // 更新当前主页面网格列数
        albumsGridColumnCount = validColumns
        
        // 从配置文件读取当前相册配置
        val albumConfig = ConfigManager.readAlbumConfig()
        
        // 根据当前屏幕方向更新对应的列数
        val orientation = getCurrentOrientation()
        when (orientation) {
            android.content.res.Configuration.ORIENTATION_LANDSCAPE -> {
                albumConfig.albumsGridColumns.landscape = validColumns
            }
            else -> {
                albumConfig.albumsGridColumns.portrait = validColumns
            }
        }
        
        // 保存回配置文件
        ConfigManager.writeAlbumConfig(albumConfig)
    }
    
    /**
     * 处理返回按钮点击
     */
    fun handleBackPress() {
        if (isSelectionMode) {
            // 如果处于选择模式，清除选择并退出选择模式
            selectionManager.clearSelection()
            selectionManager.toggleSelectionMode()
        } else if (showMoveDialog) {
            // 如果移动对话框显示，关闭对话框
            uiStateManager.hideMoveDialog()
        } else if (showCreateAlbumDialog) {
            // 如果创建相册对话框显示，关闭对话框
            uiStateManager.hideCreateAlbumDialog()
        } else {
            // 其他情况，执行屏幕返回
            val wasInAlbumDetail = currentScreen is Screen.AlbumDetail
            
            // 在返回操作之前只刷新选择模式状态，避免不必要的UI刷新
            if (wasInAlbumDetail) {
                refreshManager.refreshSelectionMode()
            }
            
            screenManager.handleBackPress()
        }
    }
    
    // 此处的对话框显示/隐藏方法已在文件上方提供，不再重复定义
    
    /**
     * 检查图片是否被选中
     */
    fun isImageSelected(image: ImageItem): Boolean {
        return selectionManager.isImageSelected(image)
    }
    
    /**
     * 释放资源
     */
    override fun onCleared() {
        super.onCleared()
        mediaContentManager.release()
    }

    // 时间属性更新入口：对选中图片批量更新拍摄或修改时间
    fun updateSelectedTakenTime(takenTimeMillis: Long) {
        val targets = selectedImages
        if (targets.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            targets.forEach { item ->
                TimeMetadataUpdater.updateTakenTimeWithExif(context, item.uri, takenTimeMillis)
            }
        }
    }

    // 将选中图片的修改时间与拍摄时间批量设为当前时间；按传入顺序（当前网格从上到下）每秒递减，
    // 使结果在按修改时间/拍摄时间排序时仍保持原有先后顺序
    fun updateSelectedModifyTimeToNow(orderedTargets: List<ImageItem>) {
        if (orderedTargets.isEmpty()) return
        val nowSeconds = System.currentTimeMillis() / 1000
        viewModelScope.launch(Dispatchers.IO) {
            var modifyOk = 0
            var takenOk = 0
            orderedTargets.forEachIndexed { index, item ->
                val targetMillis = (nowSeconds - index) * 1000L
                // 先写拍摄时间（EXIF），再落修改时间（文件 mtime）；两次重扫后 MediaStore 的
                // DATE_TAKEN 与 DATE_MODIFIED 都来自同一份文件状态，避免先改 mtime 使拍摄时间被带偏
                if (TimeMetadataUpdater.updateTakenTimeWithExif(context, item.uri, targetMillis)) {
                    takenOk++
                }
                if (TimeMetadataUpdater.updateModifyTime(context, item.uri, targetMillis)) {
                    modifyOk++
                }
            }
            val failed = orderedTargets.size - modifyOk
            val msg = when {
                failed == 0 && takenOk == orderedTargets.size ->
                    "已将 ${orderedTargets.size} 张图片的修改时间与拍摄时间更新为当前时间"
                failed == 0 ->
                    "修改时间已全部更新，拍摄时间成功 $takenOk 张（其余可能为不支持格式）"
                else -> "更新成功 $modifyOk 张，失败 $failed 张"
            }
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                // 时间戳变化后重新读取媒体并应用当前排序，等价于手动“刷新”，否则列表顺序不会更新
                if (modifyOk > 0) refreshMedia()
            }
        }
    }
    
    // ==================== 过滤管理功能 ====================
    
    fun resetAllTagFilters() {
        _tagViewModel.resetAllTagStates()
        clearFilterCache()
    }
    
    /**
     * 分享选中的图片
     */
    fun shareSelectedImages() {
        val selectedImages = selectionManager.selectedImages
        if (selectedImages.isEmpty()) {
            android.widget.Toast.makeText(
                context,
                "请先选择要分享的图片",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }

        try {
            val uris = mutableListOf<Uri>()
            val fileProviderAuthority = "${context.packageName}.fileprovider"

            // 处理所有文件：私密文件（file://）复制到缓存再通过 FileProvider 暴露
            selectedImages.forEach { imageItem ->
                val uri = if (imageItem.uri.scheme == "file") {
                    val sourceFile = File(imageItem.uri.path!!)
                    // 复制到 cache/share/ 下，防止 . 前缀文件夹导致目标应用无法读取
                    val shareDir = java.io.File(context.cacheDir, "share")
                    if (!shareDir.exists()) shareDir.mkdirs()
                    val cacheFile = java.io.File(shareDir, sourceFile.name)
                    try {
                        if (!cacheFile.exists()) {
                            sourceFile.inputStream().use { input ->
                                cacheFile.outputStream().use { output ->
                                    input.copyTo(output)
                                }
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("MainViewModel", "复制到缓存失败: ${imageItem.uri}", e)
                    }
                    FileProvider.getUriForFile(context, fileProviderAuthority, cacheFile)
                } else {
                    imageItem.uri
                }
                uris.add(uri)
            }

            if (uris.isNotEmpty()) {
                val hasImage = selectedImages.any { !it.isVideo }
                val hasVideo = selectedImages.any { it.isVideo }
                val mimeType = when {
                    hasImage && hasVideo -> "*/*"
                    hasVideo -> "video/*"
                    else -> "image/*"
                }
                val title = if (hasVideo && !hasImage) "分享视频" else "分享图片"

                val shareIntent = Intent().apply {
                    action = Intent.ACTION_SEND_MULTIPLE
                    type = mimeType
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

                    // 通过 clipData 为所有 content URI 授予读权限
                    if (uris.isNotEmpty()) {
                        clipData = android.content.ClipData.newRawUri("", uris[0]).also { clip ->
                            for (i in 1 until uris.size) {
                                clip.addItem(android.content.ClipData.Item(uris[i]))
                            }
                        }
                    }
                }

                val chooserIntent = Intent.createChooser(shareIntent, title)
                chooserIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                chooserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(chooserIntent)

                // 分享完成后异步清理缓存文件（延迟 30 秒以确保目标应用已读取）
                kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                    kotlinx.coroutines.delay(30_000L)
                    val shareDir = java.io.File(context.cacheDir, "share")
                    if (shareDir.exists()) {
                        shareDir.listFiles()?.forEach { it.delete() }
                        shareDir.delete()
                    }
                }

                android.util.Log.d("MainViewModel", "分享 ${uris.size} 个文件")
            } else {
                android.widget.Toast.makeText(
                    context,
                    "没有找到可分享的图片",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "分享图片失败: ${e.message}", e)
            android.widget.Toast.makeText(
                context,
                "分享失败: ${e.message}",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }
    
    /**
     * 临时展示：将选中图片复制到 YuMoBox/temporary/，1 分钟后自动清理
     */
    fun temporaryExposeSelectedImages() {
        val selected = selectionManager.selectedImages
        if (selected.isEmpty()) {
            android.widget.Toast.makeText(context, "请先选择图片", android.widget.Toast.LENGTH_SHORT).show()
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val tempDir = java.io.File(
                    com.example.yumoflatimagemanager.utils.StoragePathCompat.getYuMoBoxDirectory(context),
                    "temporary"
                )
                if (!tempDir.exists()) tempDir.mkdirs()

                selected.forEach { imageItem ->
                    val name = imageItem.name ?: "temp_${System.currentTimeMillis()}_${imageItem.hashCode()}"
                    val target = java.io.File(tempDir, name)
                    try {
                        val inputStream = context.contentResolver.openInputStream(imageItem.uri)
                        inputStream?.use { input ->
                            target.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("MainViewModel", "复制临时文件失败: ${imageItem.uri}", e)
                    }
                }

                // 通知系统扫描新文件，使其他应用也能看到
                val scannedFiles = tempDir.listFiles()?.filter { it.exists() && it.isFile } ?: emptyList()
                if (scannedFiles.isNotEmpty()) {
                    val uris = scannedFiles.map { android.net.Uri.fromFile(it) }.toTypedArray()
                    android.media.MediaScannerConnection.scanFile(
                        context,
                        scannedFiles.map { it.absolutePath }.toTypedArray(),
                        null,
                        null
                    )
                }

                com.example.yumoflatimagemanager.temp.TemporaryFileCleanupWorker.schedule(context)

                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        "已复制到 YuMoBox/temporary，1 分钟后自动清理",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "临时展示失败", e)
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(context, "临时展示失败: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * 移动标签到新位置（拖拽排序）
     * @param fromIndex 源位置索引
     * @param toIndex 目标位置索引
     */
    fun moveTag(fromIndex: Int, toIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 获取当前标签列表
                val currentTags = tagsFlow.first()
                if (fromIndex < 0 || fromIndex >= currentTags.size || 
                    toIndex < 0 || toIndex >= currentTags.size || 
                    fromIndex == toIndex) {
                    return@launch
                }
                
                // 实现插入逻辑：将标签插入到目标位置，后面的标签排序值+1
                insertTagAtPosition(currentTags, fromIndex, toIndex)
                
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 分组内移动标签排序
     * @param fromIndex 源位置索引（基于可见标签列表）
     * @param toIndex 目标位置索引（基于可见标签列表）
     * @param isWithReferences 是否是有引用标签的本体标签组
     * @param visibleTags 当前可见的标签列表（已过滤，如标签组过滤、搜索过滤等）
     */
    fun moveTagInGroup(
        fromIndex: Int, 
        toIndex: Int, 
        isWithReferences: Boolean,
        visibleTags: List<com.example.yumoflatimagemanager.data.local.TagWithChildren>
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 使用传入的可见标签列表，而不是重新获取和过滤
                // 这样可以确保排序只基于当前显示的标签，忽略被过滤掉的标签
                if (fromIndex < 0 || fromIndex >= visibleTags.size || 
                    toIndex < 0 || toIndex >= visibleTags.size || 
                    fromIndex == toIndex) {
                    return@launch
                }
                
                // 在组内实现插入逻辑
                insertTagAtPositionInGroup(visibleTags, fromIndex, toIndex, isWithReferences)
                
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 分组内实现插入逻辑：将标签插入到目标位置，使用分组排序值
     * 基于可见标签的排序值计算，确保只考虑当前显示的标签（如标签组过滤后的标签）
     */
    private suspend fun insertTagAtPositionInGroup(
        visibleTags: List<com.example.yumoflatimagemanager.data.local.TagWithChildren>,
        fromIndex: Int,
        toIndex: Int,
        isWithReferences: Boolean
    ) {
        if (fromIndex == toIndex) return
        
        val movedTag = visibleTags[fromIndex]
        
        // 获取排序值字段
        val getSortOrder: (com.example.yumoflatimagemanager.data.local.TagEntity) -> Int = 
            if (isWithReferences) { tag -> tag.referencedGroupSortOrder } else { tag -> tag.normalGroupSortOrder }
        
        // 基于可见标签的排序值计算新的排序值
        val newSortOrder = when {
            toIndex == 0 -> {
                // 移动到第一个位置：使用第一个可见标签的排序值 - 1000
                val firstTag = visibleTags[0]
                val firstSortOrder = getSortOrder(firstTag.tag)
                firstSortOrder - 1000
            }
            toIndex >= visibleTags.size - 1 || toIndex >= visibleTags.size -> {
                // 移动到最后一个位置：使用最后一个可见标签的排序值 + 1000
                val lastTag = visibleTags[visibleTags.size - 1]
                val lastSortOrder = getSortOrder(lastTag.tag)
                lastSortOrder + 1000
            }
            else -> {
                // 移动到中间位置：在前后两个可见标签的排序值之间插入
                val prevTag = visibleTags[toIndex - 1]
                val nextTag = visibleTags[toIndex]
                val prevSortOrder = getSortOrder(prevTag.tag)
                val nextSortOrder = getSortOrder(nextTag.tag)
                
                // 如果间隔足够大，使用平均值；否则使用固定间隔
                val gap = nextSortOrder - prevSortOrder
                if (gap > 2) {
                    // 间隔足够大，使用平均值
                    (prevSortOrder + nextSortOrder) / 2
                } else {
                    // 间隔太小，使用固定间隔
                    prevSortOrder + 500
                }
            }
        }
        
        // 只更新被移动标签的排序值
        if (isWithReferences) {
            tagRepo.updateReferencedGroupSortOrder(movedTag.tag.id, newSortOrder)
        } else {
            tagRepo.updateNormalGroupSortOrder(movedTag.tag.id, newSortOrder)
        }
        println("DEBUG: 分组内更新标签 ${movedTag.tag.name} 的${if (isWithReferences) "引用组" else "普通组"}排序值为 $newSortOrder（基于可见标签排序）")
    }
    
    /**
     * 实现插入逻辑：将标签插入到目标位置，使用新的分组排序字段
     */
    private suspend fun insertTagAtPosition(
        tags: List<com.example.yumoflatimagemanager.data.local.TagWithChildren>,
        fromIndex: Int,
        toIndex: Int
    ) {
        if (fromIndex == toIndex) return
        
        val movedTag = tags[fromIndex]
        val targetTag = tags[toIndex]
        
        // 判断移动的标签和目标位置的标签属于哪个组
        val movedTagHasReferences = movedTag.referencedTags.isNotEmpty()
        val targetTagHasReferences = targetTag.referencedTags.isNotEmpty()
        
        // 如果两个标签属于不同的组，需要先处理组切换
        if (movedTagHasReferences != targetTagHasReferences) {
            // 标签需要切换组
            handleTagGroupSwitch(movedTag.tag.id, targetTagHasReferences)
        }
        
        // 现在两个标签在同一个组内，使用分组内排序
        val isWithReferences = targetTagHasReferences
        val groupTags = if (isWithReferences) {
            tags.filter { it.referencedTags.isNotEmpty() }
        } else {
            tags.filter { it.referencedTags.isEmpty() }
        }
        
        // 找到在组内的索引
        val fromGroupIndex = groupTags.indexOf(movedTag)
        val toGroupIndex = groupTags.indexOf(targetTag)
        
        if (fromGroupIndex >= 0 && toGroupIndex >= 0) {
            // 在组内进行排序
            insertTagAtPositionInGroup(groupTags, fromGroupIndex, toGroupIndex, isWithReferences)
        }
    }
    
    // 注意：以下方法已被新的分组排序逻辑替代，不再需要
    // updateAffectedTagsSortOrderForInsertion, updateAffectedTagsSortOrder, reindexAllTags
    // 新的排序逻辑在 insertTagAtPositionInGroup 中处理
    
    
    /**
     * 刷新标签列表
     */
    fun refreshTags() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 强制刷新标签数据
                tagRepo.refreshTags()
                println("DEBUG: 标签列表已刷新")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 移动子标签排序（引用标签就是子标签）
     * @param parentTagId 父标签ID
     * @param fromIndex 源位置索引
     * @param toIndex 目标位置索引
     */
    fun moveChildTag(parentTagId: Long, fromIndex: Int, toIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 获取父标签的引用标签列表
                val parentTag = tagRepo.getTagById(parentTagId)
                if (parentTag == null) {
                    println("DEBUG: 父标签不存在，ID=$parentTagId")
                    return@launch
                }
                
                // 获取所有引用标签并按引用关系的sortOrder排序
                val referencedTags = tagRepo.getTagReferences(parentTagId)
                    .sortedBy { it.referenceSortOrder }  // 使用引用关系的sortOrder
                
                println("DEBUG: 子标签排序 - 父标签ID: $parentTagId, 从 $fromIndex 到 $toIndex")
                println("DEBUG: 引用标签数量: ${referencedTags.size}")
                println("DEBUG: 引用标签列表: ${referencedTags.map { "${it.tag.name}(refSortOrder=${it.referenceSortOrder})" }}")
                
                if (fromIndex < 0 || fromIndex >= referencedTags.size || 
                    toIndex < 0 || toIndex >= referencedTags.size || 
                    fromIndex == toIndex) {
                    println("DEBUG: 索引无效或相同 - fromIndex=$fromIndex, toIndex=$toIndex, size=${referencedTags.size}")
                    return@launch
                }
                
                // 实现子标签插入逻辑
                insertChildTagAtPosition(parentTagId, referencedTags, fromIndex, toIndex)
                
                // 强制刷新标签列表以确保UI更新
                println("DEBUG: 排序完成，刷新标签列表")
                tagRepo.refreshTags()
                
                // 触发标签引用刷新，更新UI
                withContext(Dispatchers.Main) {
                    _tagViewModel.triggerTagReferenceRefresh()
                }
                println("DEBUG: 已触发标签引用刷新")
                
            } catch (e: Exception) {
                println("DEBUG: 移动子标签时发生错误: ${e.message}")
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 实现子标签插入逻辑
     */
    private suspend fun insertChildTagAtPosition(
        parentTagId: Long,
        referencedTags: List<com.example.yumoflatimagemanager.data.repo.TagWithReferenceOrder>,  // 修改类型
        fromIndex: Int,
        toIndex: Int
    ) {
        if (fromIndex == toIndex) return
        
        val movedTag = referencedTags[fromIndex]
        
        // 使用引用关系的sortOrder计算新值
        val newSortOrder = calculateNewReferenceSortOrder(referencedTags, fromIndex, toIndex)
        
        // 更新被移动标签的引用关系排序值
        tagRepo.updateTagReferenceSort(parentTagId, movedTag.tag.id, newSortOrder)
        println("DEBUG: 更新引用标签 ${movedTag.tag.name} 的排序值为 $newSortOrder")
        
        // 更新受影响的其他引用标签排序值
        updateAffectedChildTagsSortOrder(parentTagId, referencedTags, fromIndex, toIndex)
        
        // 检查并修复可能的排序值重复
        tagRepo.checkAndFixSortOrderDuplicates(parentTagId)
    }
    
    /**
     * 计算新的引用关系排序值，确保唯一性
     */
    private fun calculateNewReferenceSortOrder(
        referencedTags: List<com.example.yumoflatimagemanager.data.repo.TagWithReferenceOrder>,
        fromIndex: Int,
        toIndex: Int
    ): Int {
        return when {
            toIndex == 0 -> {
                // 插入到第一个位置：使用第一个标签的引用排序值减1000
                val firstTag = referencedTags[0]
                firstTag.referenceSortOrder - 1000
            }
            toIndex >= referencedTags.size - 1 -> {
                // 插入到最后一个位置：使用最后一个标签的引用排序值加1000
                val lastTag = referencedTags[referencedTags.size - 1]
                lastTag.referenceSortOrder + 1000
            }
            toIndex < fromIndex -> {
                // 向前插入：使用目标位置和前一位置引用排序值的中间值
                val targetTag = referencedTags[toIndex]
                val prevTag = if (toIndex > 0) referencedTags[toIndex - 1] else null
                if (prevTag != null) {
                    (prevTag.referenceSortOrder + targetTag.referenceSortOrder) / 2
                } else {
                    targetTag.referenceSortOrder - 500
                }
            }
            else -> {
                // 向后插入：使用目标位置和后一位置引用排序值的中间值
                val targetTag = referencedTags[toIndex]
                val nextTag = if (toIndex < referencedTags.size - 1) referencedTags[toIndex + 1] else null
                if (nextTag != null) {
                    (targetTag.referenceSortOrder + nextTag.referenceSortOrder) / 2
                } else {
                    targetTag.referenceSortOrder + 500
                }
            }
        }
    }
    
    /**
     * 更新受影响的子标签排序值
     */
    private suspend fun updateAffectedChildTagsSortOrder(
        parentTagId: Long,
        referencedTags: List<com.example.yumoflatimagemanager.data.repo.TagWithReferenceOrder>,
        fromIndex: Int,
        toIndex: Int
    ) {
        // 由于使用了中间值计算，大多数情况下不需要调整其他标签的排序值
        // 只有在排序值过于接近时才需要重新分配
        if (needsReferenceSortOrderRedistribution(referencedTags)) {
            redistributeReferenceSortOrders(parentTagId, referencedTags)
        }
    }
    
    /**
     * 检查是否需要重新分配引用关系排序值
     */
    private fun needsReferenceSortOrderRedistribution(
        referencedTags: List<com.example.yumoflatimagemanager.data.repo.TagWithReferenceOrder>
    ): Boolean {
        // 检查是否有引用排序值过于接近（差值小于10）
        for (i in 0 until referencedTags.size - 1) {
            val current = referencedTags[i].referenceSortOrder
            val next = referencedTags[i + 1].referenceSortOrder
            if (next - current < 10) {
                return true
            }
        }
        return false
    }
    
    /**
     * 重新分配引用关系排序值，确保唯一性和足够的间隔
     */
    private suspend fun redistributeReferenceSortOrders(
        parentTagId: Long,
        referencedTags: List<com.example.yumoflatimagemanager.data.repo.TagWithReferenceOrder>
    ) {
        println("DEBUG: 重新分配引用关系排序值以确保唯一性")
        
        // 使用批量更新避免并发冲突
        val updates = referencedTags.mapIndexed { index, tagWithOrder ->
            val newSortOrder = (index + 1) * 1000  // 使用1000的间隔
            Triple(parentTagId, tagWithOrder.tag.id, newSortOrder)
        }
        
        // 批量执行更新
        updates.forEach { (parentId, childId, sortOrder) ->
            tagRepo.updateTagReferenceSort(parentId, childId, sortOrder)
            println("DEBUG: 重新分配引用标签排序值为 $sortOrder")
        }
    }
    
    
    /**
     * 重置标签排序（按名称排序）
     */
    fun resetTagSort() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val currentTags = tagsFlow.first()
                currentTags.sortedBy { it.tag.name }.forEachIndexed { index, tagWithChildren ->
                    val newSortOrder = (index + 1) * 1000  // 使用1000的间隔确保唯一性
                    tagRepo.updateTagSort(tagWithChildren.tag.id, newSortOrder)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 重置引用标签排序（按名称排序）
     */
    fun resetReferencedTagSort(parentTagId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val referencedTags = tagRepo.getTagReferences(parentTagId).sortedBy { it.tag.name }
                referencedTags.forEachIndexed { index, refTag ->
                    val newSortOrder = (index + 1) * 1000  // 使用1000的间隔确保唯一性
                    tagRepo.updateTagReferenceSort(parentTagId, refTag.tag.id, newSortOrder)
                    println("DEBUG: 重置引用标签 ${refTag.tag.name} 的排序值为 $newSortOrder")
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 检查并修复所有标签的排序值唯一性
     */
    fun checkAndFixAllSortOrders() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val currentTags = tagsFlow.first()
                
                // 重新分配主标签的排序值
                currentTags.forEachIndexed { index, tagWithChildren ->
                    val newSortOrder = (index + 1) * 1000
                    tagRepo.updateTagSort(tagWithChildren.tag.id, newSortOrder)
                    println("DEBUG: 重新分配主标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
                }
                
                // 检查并修复引用标签的排序值
                currentTags.forEach { tagWithChildren ->
                    tagRepo.checkAndFixSortOrderDuplicates(tagWithChildren.tag.id)
                }
                
                println("DEBUG: 完成所有标签排序值检查和修复")
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 重新分配所有标签的排序值，确保唯一性和连续性
     */
    private suspend fun redistributeAllTagSortOrders() {
        try {
            val currentTags = tagsFlow.first()
            
            // 分别处理两个组的排序值重新分配
            val tagsWithReferences = currentTags.filter { it.referencedTags.isNotEmpty() }
            val tagsWithoutReferences = currentTags.filter { it.referencedTags.isEmpty() }
            
            // 重新分配有引用标签的本体标签组的排序值
            tagsWithReferences.forEachIndexed { index, tagWithChildren ->
                val newSortOrder = (index + 1) * 1000  // 从1000开始，间隔1000
                tagRepo.updateReferencedGroupSortOrder(tagWithChildren.tag.id, newSortOrder)
                println("DEBUG: 重新分配有引用标签的本体标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
            }
            
            // 重新分配无引用标签的本体标签组的排序值
            tagsWithoutReferences.forEachIndexed { index, tagWithChildren ->
                val newSortOrder = (index + 1) * 1000  // 从1000开始，间隔1000
                tagRepo.updateNormalGroupSortOrder(tagWithChildren.tag.id, newSortOrder)
                println("DEBUG: 重新分配无引用标签的本体标签 ${tagWithChildren.tag.name} 的排序值为 $newSortOrder")
            }
            
            println("DEBUG: 完成所有标签排序值重新分配")
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
    
    /**
     * 当标签引用状态发生变化时，移动到正确的组
     * @param tagId 标签ID
     * @param hasReferences 是否有引用
     */
    fun moveTagToCorrectGroup(tagId: Long, hasReferences: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val currentTags = tagsFlow.first()
                val tag = currentTags.find { it.tag.id == tagId }
                if (tag == null) return@launch
                
                val baseSortOrder = if (hasReferences) 1000 else 100000
                val newSortOrder = baseSortOrder  // 移动到组的最上面
                
                tagRepo.updateTagSort(tagId, newSortOrder)
                println("DEBUG: 移动标签 ${tag.tag.name} 到${if (hasReferences) "有引用" else "无引用"}组，排序值为 $newSortOrder")
                
                // 重新分配排序值
                redistributeAllTagSortOrders()
                
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 处理标签在两组之间切换时的排序值分配
     * @param tagId 标签ID
     * @param hasReferences 是否有引用
     */
    fun handleTagGroupSwitch(tagId: Long, hasReferences: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val allTags = tagsFlow.first()
                val tag = allTags.find { it.tag.id == tagId }
                if (tag == null) return@launch
                
                if (hasReferences) {
                    // 标签从普通组切换到有引用组
                    // 清空普通组排序值，设置引用组排序值
                    tagRepo.updateNormalGroupSortOrder(tagId, 0)
                    
                    val tagsWithReferences = allTags.filter { it.referencedTags.isNotEmpty() }
                    val newSortOrder = if (tagsWithReferences.isEmpty()) {
                        1000
                    } else {
                        val minSortOrder = tagsWithReferences.minOf { it.tag.referencedGroupSortOrder }
                        if (minSortOrder > 0) minSortOrder - 1000 else 1000
                    }
                    tagRepo.updateReferencedGroupSortOrder(tagId, newSortOrder)
                    println("DEBUG: 标签 ${tag.tag.name} 切换到有引用组，排序值: $newSortOrder")
                    
                } else {
                    // 标签从有引用组切换到普通组
                    // 清空引用组排序值，设置普通组排序值
                    tagRepo.updateReferencedGroupSortOrder(tagId, 0)
                    
                    val tagsWithoutReferences = allTags.filter { it.referencedTags.isEmpty() }
                    val newSortOrder = if (tagsWithoutReferences.isEmpty()) {
                        1000
                    } else {
                        val minSortOrder = tagsWithoutReferences.minOf { it.tag.normalGroupSortOrder }
                        if (minSortOrder > 0) minSortOrder - 1000 else 1000
                    }
                    tagRepo.updateNormalGroupSortOrder(tagId, newSortOrder)
                    println("DEBUG: 标签 ${tag.tag.name} 切换到普通组，排序值: $newSortOrder")
                }
                
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 处理新创建标签的默认位置
     * @param tagId 新标签ID
     */
    fun setNewTagDefaultPosition(tagId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 新标签默认在无引用组的最上面
                val baseSortOrder = 1000
                tagRepo.updateNormalGroupSortOrder(tagId, baseSortOrder)
                println("DEBUG: 新标签默认位置设置为无引用组最上面，排序值为 $baseSortOrder")
                
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    /**
     * 选择标签
     */
    fun selectTag(tagId: Long) {
        // 这里可以添加选择标签的逻辑，比如更新UI状态
        println("DEBUG: 选择标签 $tagId")
    }
    
    // ==================== 文件操作相关方法 ====================
    
    /**
     * 显示相册选择屏幕
     */
    fun showAlbumSelection() {
        showAlbumSelectionScreen = true
    }
    
    /**
     * 隐藏相册选择屏幕
     */
    fun hideAlbumSelection() {
        albumSelectionExitAnimation = AlbumSelectionExitAnimation.SLIDE_OUT
        showAlbumSelectionScreen = false
        selectedTargetAlbum = null
    }
    
    /**
     * 选择目标相册
     */
    fun selectTargetAlbum(album: Album) {
        selectedTargetAlbum = album
        albumSelectionExitAnimation = AlbumSelectionExitAnimation.FADE_OUT
        showAlbumSelectionScreen = false
        showMoveCopyDialog = true
    }
    
    /**
     * 隐藏移动/复制对话框
     */
    fun hideMoveCopyDialog() {
        showMoveCopyDialog = false
        selectedTargetAlbum = null
    }
    
    /**
     * 执行移动操作（带防重复点击和 IO 调度器）
     */
    fun performMoveOperation() {
        val targetAlbum = selectedTargetAlbum ?: return
        // ★ 在 Main 上快照选中列表（只需一次）
        val snapshotImages = selectedImages
        if (snapshotImages.isEmpty()) return

        if (!ensureManageAllFilesPermissionForFileOps()) {
            showMoveCopyDialog = false
            return
        }
        showMoveCopyDialog = false

        val imageIds = snapshotImages.map { it.id }.toSet()

        // ★ 乐观更新：立即反馈，不等文件处理完（排队时也立即生效）
        selectionManager.toggleSelectionMode()
        removeImagesFromView(imageIds)
        addPendingOperationImageIds(imageIds)
        val isQueued = operationInProgress.get() && operationQueue.isNotEmpty()
        android.widget.Toast.makeText(
            context,
            if (isQueued) "已排队移动${snapshotImages.size}张图片到${targetAlbum.name}…"
            else "正在移动${snapshotImages.size}张图片到${targetAlbum.name}…",
            android.widget.Toast.LENGTH_SHORT
        ).show()

        enqueueOperation {
            executeMoveOperation(targetAlbum, snapshotImages, imageIds)
        }
    }

    private fun executeMoveOperation(
        targetAlbum: com.example.yumoflatimagemanager.data.Album,
        snapshotImages: List<com.example.yumoflatimagemanager.data.ImageItem>,
        imageIds: Set<String>
    ) {
        currentOperationJob?.cancel()
        currentOperationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val targetPath = com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(context, targetAlbum.name, targetAlbum.isPrivate)
                android.util.Log.d("MainViewModel", "移动操作目标路径: $targetPath, 相册: ${targetAlbum.name}, isPrivate: ${targetAlbum.isPrivate}")

                val result = com.example.yumoflatimagemanager.media.FileOperationManager.moveFilesToAlbum(
                    context = context,
                    images = snapshotImages,
                    targetAlbumPath = targetPath,
                    callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {}

                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {
                            // ★ 通过 Main 协程更新 UI（回调非挂起函数）
                            viewModelScope.launch(Dispatchers.Main) {
                                if (result.success) {
                                    snapshotImages.forEach { image ->
                                        addMovedImageName(image.name ?: "")
                                    }
                                    // 刷新完成后才移除 pending，避免中途缓存闪回
                                    refreshMedia(onDone = { removePendingOperationImageIds(imageIds) })
                                    android.widget.Toast.makeText(
                                        context,
                                        "已移动${snapshotImages.size}张图片到${targetAlbum.name}",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    // 失败：重新加载，恢复被乐观移除的图片
                                    refreshMedia(onDone = { removePendingOperationImageIds(imageIds) })
                                    android.widget.Toast.makeText(
                                        context,
                                        "移动操作失败: ${result.message}",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    refreshMedia(onDone = { removePendingOperationImageIds(imageIds) })
                    android.widget.Toast.makeText(
                        context,
                        "移动操作失败: ${e.message}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                // ★ 解锁并处理下一个排队操作
                operationInProgress.set(false)
                processNextOperation()
            }
        }
    }
    
    /**
     * 执行复制操作（带队列和 IO 调度器）
     */
    fun performCopyOperation() {
        val targetAlbum = selectedTargetAlbum ?: return
        val snapshotImages = selectedImages
        if (snapshotImages.isEmpty()) return

        if (!ensureManageAllFilesPermissionForFileOps()) {
            showMoveCopyDialog = false
            return
        }
        showMoveCopyDialog = false

        // ★ 乐观更新：立即反馈，不等文件处理完（排队时也立即生效）
        selectionManager.toggleSelectionMode()
        val isQueued = operationInProgress.get() && operationQueue.isNotEmpty()
        android.widget.Toast.makeText(
            context,
            if (isQueued) "已排队复制${snapshotImages.size}张图片到${targetAlbum.name}…"
            else "正在复制${snapshotImages.size}张图片到${targetAlbum.name}…",
            android.widget.Toast.LENGTH_SHORT
        ).show()

        enqueueOperation {
            executeCopyOperation(targetAlbum, snapshotImages)
        }
    }

    private fun executeCopyOperation(
        targetAlbum: com.example.yumoflatimagemanager.data.Album,
        snapshotImages: List<com.example.yumoflatimagemanager.data.ImageItem>
    ) {
        currentOperationJob?.cancel()
        currentOperationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val targetPath = com.example.yumoflatimagemanager.media.FileOperationManager.getAlbumPhysicalPath(context, targetAlbum.name, targetAlbum.isPrivate)
                android.util.Log.d("MainViewModel", "复制操作目标路径: $targetPath, 相册: ${targetAlbum.name}, isPrivate: ${targetAlbum.isPrivate}")

                val result = com.example.yumoflatimagemanager.media.FileOperationManager.copyFilesToAlbum(
                    context = context,
                    images = snapshotImages,
                    targetAlbumPath = targetPath,
                    callback = object : com.example.yumoflatimagemanager.media.FileOperationManager.OperationProgressCallback {
                        override fun onProgress(current: Int, total: Int, fileName: String) {}

                        override fun onCompleted(result: com.example.yumoflatimagemanager.media.FileOperationManager.OperationResult) {
                            viewModelScope.launch(Dispatchers.Main) {
                                if (result.success) {
                                    refreshMedia()
                                    android.widget.Toast.makeText(
                                        context,
                                        "已复制${snapshotImages.size}张图片到${targetAlbum.name}",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    android.widget.Toast.makeText(
                                        context,
                                        "复制操作失败: ${result.message}",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        context,
                        "复制操作失败: ${e.message}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                // ★ 解锁并处理下一个排队操作
                operationInProgress.set(false)
                processNextOperation()
            }
        }
    }
    
    /**
     * 取消当前操作
     */
    fun cancelCurrentOperation() {
        currentOperationJob?.cancel()
        showOperationProgressDialog = false
        operationProgress = 0
        operationTotal = 0
        currentOperationFileName = ""
    }
    
    // ==================== 水印功能（委托到 watermarkOps） ====================
    
    fun showWatermarkDialog() = watermarkOps.showWatermarkDialog()
    fun selectWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) = watermarkOps.selectWatermarkPreset(preset)
    fun confirmWatermarkPosition(state: com.example.yumoflatimagemanager.data.WatermarkState) = watermarkOps.confirmWatermarkPosition(state)
    fun confirmWatermarkPositionWithParams(
        paramsList: List<com.example.yumoflatimagemanager.data.ImageWatermarkParams>,
        preset: com.example.yumoflatimagemanager.data.WatermarkPreset
    ) = watermarkOps.confirmWatermarkPositionWithParams(paramsList, preset)
    fun confirmWatermarkSaveOption(option: com.example.yumoflatimagemanager.data.WatermarkSaveOption) = watermarkOps.confirmWatermarkSaveOption(option)
    fun createWatermarkPreset() = watermarkOps.createWatermarkPreset()
    fun editWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) = watermarkOps.editWatermarkPreset(preset)
    fun saveWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) = watermarkOps.saveWatermarkPreset(preset)
    fun deleteWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) = watermarkOps.deleteWatermarkPreset(preset)
    fun dismissWatermarkDialogs() = watermarkOps.dismissWatermarkDialogs()
    fun shareWatermarkPreset(preset: com.example.yumoflatimagemanager.data.WatermarkPreset) =
        watermarkOps.shareWatermarkPreset(preset)
    fun importWatermarkPreset(uri: android.net.Uri) = watermarkOps.importWatermarkPreset(uri)
    
}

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
        val images = selectionManager.selectedImages.toList()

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

/**
 * 相册选择屏幕的退出动画类型
 */
enum class AlbumSelectionExitAnimation {
    SLIDE_OUT,  // 从左边滑出
    FADE_OUT    // 淡出
}