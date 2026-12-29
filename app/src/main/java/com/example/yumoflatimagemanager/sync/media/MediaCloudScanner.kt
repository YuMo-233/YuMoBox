package com.example.yumoflatimagemanager.sync.media

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.graph.DriveItemDto
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * 把 Graph 的 `{ROOT}/album/` 响应映射成缓存模型与 [ImageItem]（云图）。纯函数，便于单测。
 *
 * 云图身份 = Graph `driveItem.id`（不可变）。界面用的相册 id 前缀 `cloud_` 与之拼接，
 * 避免与本地相册（bucket 名）撞车。
 */
object MediaCloudScanner {

    /** 云相册在界面层的 id 前缀，与本地相册名区分开。 */
    const val CLOUD_ALBUM_ID_PREFIX = "cloud_"

    /** 相册 id（界面层）→ 云端 driveItem id。 */
    fun cloudDriveIdOf(albumId: String): String? =
        albumId.removePrefix(CLOUD_ALBUM_ID_PREFIX)
            .takeIf { it != albumId && it.isNotEmpty() }

    /** 云端 driveItem id → 相册 id（界面层）。 */
    fun albumIdOf(cloudDriveId: String): String = "$CLOUD_ALBUM_ID_PREFIX$cloudDriveId"

    /**
     * 相册文件夹项 → [CachedCloudAlbum]（images 留空，由 [buildAlbumImages] 填）。
     * @param item 必须是 folder 项。
     */
    fun toCachedAlbum(item: DriveItemDto): CachedCloudAlbum? {
        val id = item.id ?: return null
        val name = item.name ?: return null
        return CachedCloudAlbum(
            cloudDriveId = id,
            name = name,
            childCount = item.folder?.childCount ?: 0
        )
    }

    /**
     * 某个相册下的子项（图片文件）→ 缓存条目列表。
     * 只收"文件"项（有 `file` facet、无 `folder`）；跳过子目录（P0 不支持嵌套相册）。
     */
    fun buildAlbumImages(items: List<DriveItemDto>): List<CachedCloudImage> =
        items.filter { it.folder == null && it.file != null }
            .mapNotNull { item ->
                val id = item.id ?: return@mapNotNull null
                CachedCloudImage(
                    remoteId = id,
                    name = item.name ?: id,
                    size = item.size ?: 0,
                    eTag = item.eTag ?: "",
                    captureMillis = captureMillisOf(item),
                    // 可信 = 真命中了 createdDateTime；回退到 lastModifiedDateTime 的只是占位排序值。
                    captureTrusted = item.fileSystemInfo?.createdDateTime?.let {
                        runCatching { Instant.parse(it) }.isSuccess
                    } == true,
                    lastModifiedMillis = lastModifiedMillisOf(item)
                ).apply {
                    isVideo = item.file?.mimeType?.startsWith("video/") == true
                }
            }

    /**
     * 云图基准时间（毫秒）：优先客户端 `fileSystemInfo.createdDateTime`（上传写入的拍摄时间），
     * 缺失则退到服务端 `lastModifiedDateTime`。两者都解析失败返回 0（排序靠后，与本地一致处理）。
     */
    fun captureMillisOf(item: DriveItemDto): Long {
        val iso = item.fileSystemInfo?.createdDateTime ?: item.lastModifiedDateTime ?: return 0
        return try {
            Instant.parse(iso).toEpochMilli()
        } catch (e: DateTimeParseException) {
            0
        }
    }

    /**
     * 云图"修改时间"（毫秒）：优先客户端 `fileSystemInfo.lastModifiedDateTime`（上传时由本机回写
     * = 本地真实 mtime），退服务端顶层 `lastModifiedDateTime`。解析失败返回 0。
     *
     * 与 [captureMillisOf]（拍摄时间）**是两个值**：拍摄时间承载在 `createdDateTime`，
     * 修改时间承载在 `lastModifiedDateTime`。云图列表"按修改时间排序"必须用这个。
     */
    fun lastModifiedMillisOf(item: DriveItemDto): Long {
        val iso = item.fileSystemInfo?.lastModifiedDateTime ?: item.lastModifiedDateTime ?: return 0
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0)
    }

    /**
     * 缓存条目 → [ImageItem]（纯云态）。`uri` 是合成协议 `yumocloud://<remoteId>`。
     * @param albumName 所属相册名（写入 `albumId`，供相册页按名归属）。
     */
    fun toImageItem(cached: CachedCloudImage, albumName: String): ImageItem = ImageItem(
        id = "cloud_${cached.remoteId}",
        uri = CloudUri.of(CloudUri.oneDriveRef(cached.remoteId)),
        isVideo = cached.isVideo,
        albumId = albumName,
        name = cached.name,
        captureTime = cached.captureMillis,
        // 修改时间用云端 lastModifiedDateTime（上传回写的本地真实 mtime）；缺失才退拍摄时间占位。
        modifyTime = cached.lastModifiedMillis.takeIf { it > 0 } ?: cached.captureMillis,
        createTime = cached.captureMillis,
        size = cached.size,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = cached.remoteId
    )

    /** 从合成 uri 取云端 id（供封面/详情按 id 拉缩略图）。 */
    fun remoteIdOfUri(uri: Uri): String? = CloudUri.remoteIdOf(uri)

    /**
     * 账本中"落点文件**真实存在**"的 remoteId 集合（纯函数，注入 [exists] 便于单测）。
     *
     * **为什么需要它**：`downloadedLocations`/`downloadedIds` 记的是"**曾**下载到本机"的账本，
     * 不是"**此刻**文件还在"的事实——文件可能已被释放空间删掉、被外部删除、或下载中途失败。
     * 云占位过滤若依据账本，一条残留就把该图（成片残留则整册）的云占位误滤掉，相册只剩
     * "没被记账的那张"（真机/模拟器实测：注入 19 条残留 → 整册显示 0 张）。
     *
     * 故过滤判据取**事实**：落点文件确实存在的才算"本地已有，云占位该隐藏"。
     * 落点是 `file://` 串，调用方先归一成磁盘路径再判存在。
     */
    fun liveDownloadedRemoteIds(
        locations: Map<String, String>,
        exists: (String) -> Boolean
    ): Set<String> = locations.entries
        .mapNotNullTo(HashSet()) { (remoteId, loc) -> remoteId.takeIf { exists(loc) } }

    /**
     * 并行版：下载账本可能上百条，逐条磁盘 stat 串行实测 ~400ms（冷启动可见）。
     * 按 CPU 核数分块并发 stat，结果与串行版一致（纯只读判定，无共享状态）。
     * `parallelism <= 1` 或条目太少时退回串行，行为与旧版完全相同。
     */
    /**
     * 按目录批量判定版：逐条 `File.exists()` 在真机 FUSE 上约 1.4ms/条（215 条 ≈ 300ms，
     * 冷启动首帧可见）。同一目录下的文件只需 list 一次即可判定"在不在"，
     * 帐本条目通常集中在少数几个相册目录里，实测从 300ms 降到 20ms 级。
     *
     * 只对能归一成纯磁盘路径的条目生效；`dirOf` 返回 null（如 content:// 无法直接映射）
     * 的条目回退逐条 exists。结果与逐条版一致。
     *
     * @param dirOf 落点 → (父目录路径, 文件名)；判不了返回 null
     */
    suspend fun liveDownloadedRemoteIdsByDir(
        locations: Map<String, String>,
        dirOf: (String) -> Pair<String, String>?,
        exists: (String) -> Boolean
    ): Set<String> = coroutineScope {
        val byDir = HashMap<String, MutableList<Pair<String, String>>>() // 目录 → (remoteId, 文件名)
        val fallback = ArrayList<Map.Entry<String, String>>()
        for ((remoteId, loc) in locations) {
            val (dir, name) = dirOf(loc) ?: run { fallback.add(locations.entries.first { it.key == remoteId }); null } ?: continue
            byDir.getOrPut(dir) { ArrayList() }.add(remoteId to name)
        }
        val listed = byDir.entries.map { (dir, items) ->
            async(Dispatchers.IO) {
                val names = runCatching {
                    java.io.File(dir).list()?.toHashSet() ?: emptySet()
                }.getOrDefault(emptySet())
                items.filter { (_, name) -> name in names }.map { it.first }
            }
        }.awaitAll().flatten()
        val fb = fallback.mapNotNull { (remoteId, loc) -> remoteId.takeIf { exists(loc) } }
        (listed + fb).toCollection(HashSet(locations.size))
    }

    suspend fun liveDownloadedRemoteIdsParallel(
        locations: Map<String, String>,
        exists: (String) -> Boolean
    ): Set<String> = coroutineScope {
        val parallelism = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        if (parallelism <= 1 || locations.size < 8) {
            return@coroutineScope liveDownloadedRemoteIds(locations, exists)
        }
        val entries = locations.entries.toList()
        val chunkSize = (entries.size + parallelism - 1) / parallelism
        (0 until parallelism).map { i ->
            val sub = entries.subList(
                (i * chunkSize).coerceAtMost(entries.size),
                ((i + 1) * chunkSize).coerceAtMost(entries.size)
            )
            async(Dispatchers.IO) {
                if (sub.isEmpty()) emptyList<String>() else
                    sub.mapNotNull { (remoteId, loc) -> remoteId.takeIf { exists(loc) } }
            }
        }.awaitAll().flatten().toCollection(HashSet(locations.size))
    }

    // ==================== delta 应用（纯函数，便于单测） ====================

    /**
     * 把一批 delta 变更项应用到现有相册缓存（**纯函数**，返回新 map，不改入参）。
     *
     * 规则：
     * - **目录项**（有 folder）：新增/更新相册（按 driveItem id 为身份）；
     * - **文件项**（有 file）：按 `parentReference.id` 归到所属相册；`deleted != null` → 从该相册移除；
     *   否则新增/按 remoteId 覆盖（更新 name/size/eTag/时间）；
     * - **deleted 目录**：整个相册移除；
     * - 无 `parentReference.id` 的文件项（异常）忽略。
     *
     * 为什么不直接重建：delta 只给"变更项"，未变项必须保留——重建会丢未变内容。
     */
    /** applyDelta 的详细结果：相册缓存 + 本轮发生的目录改名映射（driveId → 旧名）。 */
    data class DeltaResult(
        val albums: Map<String, CachedCloudAlbum>,
        /** driveId → 旧名（仅 name 真的变化时为非空）；供 reconcile 让本地目录跟随改名。 */
        val renamed: Map<String, String> = emptyMap()
    )

    /** 兼容入口：只取相册缓存（现有单测与调用方沿用）。 */
    fun applyDelta(
        existing: Map<String, CachedCloudAlbum>,
        delta: List<DriveItemDto>,
        /** delta 作用域根（`album/` 目录自身）的 id；它会被 Graph 作为首项返回，需排除。 */
        scopeRootId: String? = null
    ): Map<String, CachedCloudAlbum> = applyDeltaDetailed(existing, delta, scopeRootId).albums

    /**
     * 应用 delta，返回相册缓存**与改名映射**（审查 P0-6：云端目录改名后，reconcile 需要知道旧名
     * 才能把本地目录一起改，否则本地旧名目录匹配落空 → 重复下载）。
     */
    fun applyDeltaDetailed(
        existing: Map<String, CachedCloudAlbum>,
        delta: List<DriveItemDto>,
        scopeRootId: String? = null
    ): DeltaResult {
        val result = LinkedHashMap<String, CachedCloudAlbum>()
        existing.forEach { (k, v) ->
            // 深拷贝，避免改动原 map 内的可变 list
            result[k] = v.copy(images = v.images.toMutableList())
        }
        val renamed = LinkedHashMap<String, String>()

        // 第一遍：目录项（先建/删相册，保证第二遍文件能找到父）
        // 注意：**删除项不返回 folder facet**（Graph 的 deleted 项只有 id + deleted），
        // 故不能以 folder==null 判定"不是目录"——否则删相册永远无效。删除按"id 命中已知相册"处理。
        for (item in delta) {
            val id = item.id ?: continue
            // delta 作用域根（album/ 目录自身）不是相册：Graph 会把它作为首项返回，
            // 若不排除，主页会多出一个 0 项的 "album" 相册（真机实测）。
            if (id == scopeRootId) continue
            if (item.deleted != null) {
                // 删除：id 命中已知相册 → 整册移除；命中已知文件所在相册 → 由第二遍处理
                if (result.containsKey(id)) result.remove(id)
                continue
            }
            if (item.folder == null) continue
            val album = result[id]
            val name = item.name ?: album?.name ?: continue
            // 改名：同 id 但名字变了 → 记录旧名（重命名后 driveId 不变）
            if (album != null && album.name.isNotEmpty() && album.name != name) {
                renamed[id] = album.name
            }
            result[id] = CachedCloudAlbum(
                cloudDriveId = id,
                name = name,
                childCount = item.folder?.childCount ?: album?.childCount ?: 0,
                images = album?.images?.toMutableList() ?: mutableListOf()
            )
        }

        // 第二遍文件项分两步：2a 先按 remoteId 全表移除本批"现存文件"，消除移动产生的旧父幻影
        // （审查 P0-7）；2b 再归到新父相册。
        //
        // 2a：只对"新父已知"的项做预移除（parent 未知时若先移除再 add 失败，会短暂丢项）。
        val liveIds = delta.asSequence()
            .filter { it.id != null && it.id != scopeRootId && it.folder == null && it.deleted == null && it.file != null }
            .filter { it.parentReference?.id != null && result.containsKey(it.parentReference?.id) }
            .map { it.id!! }
            .toHashSet()
        if (liveIds.isNotEmpty()) {
            result.values.forEach { a ->
                if (a.images.any { it.remoteId in liveIds }) {
                    a.images = a.images.filterNot { it.remoteId in liveIds }.toMutableList()
                }
            }
        }

        // 2b：归新父（覆盖/新增），以及处理删除项
        for (item in delta) {
            val id = item.id ?: continue
            if (item.folder != null) continue
            // 删除项：可能在某个已知相册里，按 id 全表移除（删除项可能无 parentReference）
            if (item.deleted != null) {
                val parentId = item.parentReference?.id
                if (parentId != null && result.containsKey(parentId)) {
                    val album = result[parentId]!!
                    album.images = album.images.filterNot { it.remoteId == id }.toMutableList()
                } else {
                    result.values.forEach { a ->
                        a.images = a.images.filterNot { it.remoteId == id }.toMutableList()
                    }
                }
                continue
            }
            if (item.file == null) continue
            val parentId = item.parentReference?.id ?: continue
            val album = result[parentId] ?: continue
            val images = album.images
            val cached = CachedCloudImage(
                remoteId = id,
                name = item.name ?: id,
                size = item.size ?: 0,
                eTag = item.eTag ?: "",
                captureMillis = captureMillisOf(item),
                captureTrusted = item.fileSystemInfo?.createdDateTime?.let {
                    runCatching { Instant.parse(it) }.isSuccess
                } == true,
                lastModifiedMillis = lastModifiedMillisOf(item)
            ).apply { isVideo = item.file?.mimeType?.startsWith("video/") == true }
            val idx = images.indexOfFirst { it.remoteId == id }
            if (idx >= 0) images[idx] = cached else images.add(cached)
        }
        return DeltaResult(result, renamed)
    }

    /**
     * 服务商无关版 delta 应用：语义与 [applyDeltaDetailed] 完全一致，只是输入换成
     * [CloudDriveItem]（OneDrive 适配器已保留 captureTrusted/childCount 等字段）。
     */
    fun applyDriveDeltaDetailed(
        existing: Map<String, CachedCloudAlbum>,
        delta: List<CloudDriveItem>,
        scopeRootId: String? = null
    ): DeltaResult {
        val result = LinkedHashMap<String, CachedCloudAlbum>()
        existing.forEach { (k, v) ->
            result[k] = v.copy(images = v.images.toMutableList())
        }
        val renamed = LinkedHashMap<String, String>()

        for (item in delta) {
            val id = item.id.takeIf { it.isNotBlank() } ?: continue
            if (id == scopeRootId) continue
            if (item.deleted) {
                if (result.containsKey(id)) result.remove(id)
                continue
            }
            if (!item.isFolder) continue
            val album = result[id]
            val name = item.name.takeIf { it.isNotBlank() } ?: album?.name ?: continue
            if (album != null && album.name.isNotEmpty() && album.name != name) {
                renamed[album.cloudDriveId] = album.name
            }
            result[id] = CachedCloudAlbum(
                cloudDriveId = id,
                name = name,
                childCount = item.childCount ?: album?.childCount ?: 0,
                images = album?.images?.toMutableList() ?: mutableListOf()
            )
        }

        val liveIds = delta.asSequence()
            .filter { it.id.isNotBlank() && it.id != scopeRootId && !it.isFolder && !it.deleted }
            .filter { it.parentId != null && result.containsKey(it.parentId) }
            .map { it.id }
            .toHashSet()
        if (liveIds.isNotEmpty()) {
            result.values.forEach { a ->
                if (a.images.any { it.remoteId in liveIds }) {
                    a.images = a.images.filter { it.remoteId !in liveIds }.toMutableList()
                }
            }
        }

        for (item in delta) {
            val id = item.id.takeIf { it.isNotBlank() } ?: continue
            if (item.isFolder) continue
            if (item.deleted) {
                val parentId = item.parentId
                if (parentId != null && result.containsKey(parentId)) {
                    val album = result[parentId]!!
                    album.images = album.images.filter { it.remoteId != id }.toMutableList()
                } else {
                    result.values.forEach { a ->
                        a.images = a.images.filter { it.remoteId != id }.toMutableList()
                    }
                }
                continue
            }
            val parentId = item.parentId ?: continue
            val album = result[parentId] ?: continue
            val images = album.images
            val cached = CachedCloudImage(
                remoteId = id,
                name = item.name.takeIf { it.isNotBlank() } ?: id,
                size = item.sizeBytes,
                eTag = item.eTag ?: "",
                captureMillis = item.createdMillis ?: 0L,
                captureTrusted = item.captureTrusted,
                lastModifiedMillis = item.modifiedMillis ?: 0L
            ).apply {
                isVideo = item.isVideo || item.mimeType?.startsWith("video/") == true
            }
            val idx = images.indexOfFirst { it.remoteId == id }
            if (idx >= 0) images[idx] = cached else images.add(cached)
        }
        return DeltaResult(result, renamed)
    }
}
