package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.CloudRef
import java.io.File

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.utils.MediaAddressUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把「云图门牌号」（`yumocloud://<remoteId>`）写进标签身份卡的 `cloudId` 槽（阶段二，ADR 0031/0032）。
 *
 * ## 为什么需要 cloudId 槽
 *
 * 标签档案认图靠"内容哈希 + 三个地址槽"。**本地文件在时**过滤靠 `path` 槽命中，不需要 cloudId；
 * 但"释放空间"删掉本地文件后，`path`/`uri` 两个槽全变死槽，`cloudId` 是"这张图仍属该标签"的
 * **唯一存活证据**。remoteId 不可变 + 标签档案跨设备同步 → 一台设备写入，B 设备天然命中。
 *
 * ## 为什么零哈希（真机 ANR 后定案）
 *
 * 曾用"算内容哈希 → 按 hash 找卡"。内容哈希要**解码整张图，约 2.5 秒/张**；接入 50 张 = 100+ 秒
 * 密集 IO → **ANR**（真机实测：点"接入云端"后 5s 输入超时）。
 *
 * ## 为什么不需要"按相册名/文件名配对"
 *
 * 三个登记时机**都直接持有本机权威的 remoteId**，无需用云端清单去猜：
 *
 * 1. **接入上传成功后**——上传接口刚返回 `remoteId`。
 * 2. **释放空间删文件前**——`downloadedLocations` 落点表 / `img.remoteId` 给出 remoteId。
 * 3. **过滤前补登**（[backfillKnownLocal]）——同一张落点表给出 remoteId。
 *
 * 故本类只做一件事：**拿 `(本地文件路径, remoteId)` 的确定对应，写进匹配的身份卡**。
 * 全链零哈希、零解码、零猜测——配对键是**磁盘路径**（由 [pathKeyOf] 归一 file:// 与 content://），
 * 天然区分不同相册下的同名文件。
 */
object CloudTagLinker {

    private const val TAG = "CloudTagLinker"

    /** 两次「过滤前补登记」之间的最小间隔（进程内）。补登记是罕见兜底（上传时已直写 cloudId），
     *  不该每轮过滤都跑；10 分钟足够把漏网之鱼补齐，又不至于让每轮过滤都付这笔开销。 */
    private const val BACKFILL_MIN_INTERVAL_MS = 10 * 60 * 1000L

    @Volatile
    private var lastBackfillAt = 0L

    /** 测试专用：重置补登记节流窗口。 */
    @androidx.annotation.VisibleForTesting
    internal fun resetBackfillThrottleForTest() { lastBackfillAt = 0L }

    /**
     * 批量登记：把 `本地路径键 → remoteId`（**本机权威对应**，非猜测）写进匹配身份卡的 `cloudId` 槽。
     *
     * 一次读全部标签、每个被改标签写一次盘——避免逐张 IO（ANR 教训）。
     *
     * @param links 由 [pathKeyOf] 归一出的磁盘路径键 → remoteId
     * @return 被更新的身份卡数
     */
    suspend fun linkByPathKeys(
        context: Context, links: Map<String, String>, tagRepo: TagRepository, accountId: String? = null
    ): Int =
        withContext(Dispatchers.IO) {
            val provider = accountId?.let { CloudAccountRouting.providerOf(it, context) ?: return@withContext 0 }
            val addressByKey = HashMap<String, String>(links.size)
            for ((key, remoteId) in links) {
                if (key.isNotBlank() && remoteId.isNotBlank()) {
                    val ref = if (accountId != null && provider != null) CloudRef(provider, accountId, remoteId)
                        else CloudUri.oneDriveRef(remoteId)
                    addressByKey[key] = CloudUri.format(ref)
                }
            }
            if (addressByKey.isEmpty()) return@withContext 0

            // 身份卡地址槽 → 归一键：优先 path（磁盘路径，文件删了也还在），回退 uri（content:// 需反查）
            val keyOf: (TagData.ImageIdentity) -> String? = { id ->
                id.path?.takeIf { it.isNotBlank() }
                    ?: id.uri?.takeIf { it.isNotBlank() }?.let { pathKeyOf(context, it) }
            }

            var linked = 0
            for (tagData in tagRepo.getAllTagData()) {
                val pending = matchIdentities(
                    tagData.images.entries.map { it.key to it.value },
                    addressByKey,
                    keyOf
                )
                if (pending.isEmpty()) continue
                for ((hash, address) in pending) {
                    tagData.recordAddress(hash, address)
                    linked++
                }
                tagRepo.writeTagData(tagData)
            }
            if (linked > 0) Log.d(TAG, "登记云图槽：更新 $linked 张（路径匹配，零哈希）")
            linked
        }

    /** 单张登记（本机有文件 + 已知 remoteId）。 */
    suspend fun linkOne(context: Context, localUri: Uri, remoteId: String, tagRepo: TagRepository): Int =
        linkByPathKeys(context, mapOf(pathKeyOf(context, localUri.toString()) to remoteId), tagRepo)

    /**
     * 过滤启动时的"已知对应补登记"（**不联网、不按名/大小猜**）。
     *
     * 只处理对应关系**已经确定**的项：`downloadedLocations`（remoteId → 本机落点）是本机确知的
     * 一一对应。若某次下载后登记失败（如应用被杀），档案里可能仍缺 cloudId；此处在过滤前用落点表
     * 直接补写——对应关系来自本机记录，不是靠名字匹配。
     *
     * @return 本次新登记的身份卡数量
     */
    @Suppress("UNUSED_PARAMETER") // media 保留：调用方签名统一，内部已改为只看落点表（不再遍历媒体库）
    suspend fun backfillKnownLocal(context: Context, media: List<ImageItem>, tagRepo: TagRepository): Int =
        withContext(Dispatchers.IO) {
            // 节流：补登记是罕见兜底（上传成功时已直写 cloudId），不需要每轮过滤都跑。
            val now = System.currentTimeMillis()
            if (now - lastBackfillAt < BACKFILL_MIN_INTERVAL_MS) return@withContext 0
            val byAccount = CloudAlbumBindings.snapshots().entries.groupBy { it.key.accountId }
            if (byAccount.isEmpty()) return@withContext 0
            lastBackfillAt = now
            // 只读已知落点，不能为整个媒体库逐条查询 MediaStore。
            var count = 0
            for ((accountId, albums) in byAccount) {
                val owners = albums.flatMap { (binding, album) ->
                    album.images.map { it.remoteId to binding.driveId }
                }.toMap()
                val links = HashMap<String, String>()
                for ((remoteId, uri) in ConfigManager.readMediaSyncState(accountId).downloadedLocations) {
                    val driveId = owners[remoteId] ?: continue
                    val file = File(pathKeyOf(context, uri))
                    if (CloudReplicaVersions.sameFile(accountId, driveId, remoteId, file)) {
                        links[file.path] = remoteId
                    }
                }
                count += linkByPathKeys(context, links, tagRepo, accountId)
            }
            count
        }

    /** 只在本机相册锁内使用。每次切换建立一次索引，分批写回时复核实际副本和原地址。 */
    internal class AlbumRelocation(private val context: Context, private val albumId: String) {
        private val binding = CloudAlbumBindings.find(albumId)
        private val identities = binding?.let { CloudReplicaVersions.forAlbum(it.accountId, it.driveId) }.orEmpty()
        private val atPath = mutableMapOf<File, MutableSet<String>>()

        init {
            if (binding != null && identities.isNotEmpty()) {
                val locations = ConfigManager.readMediaSyncState(binding.accountId).downloadedLocations
                for (remoteId in identities.values) {
                    val uri = locations[remoteId] ?: continue
                    atPath.getOrPut(File(pathKeyOf(context, uri))) { mutableSetOf() }.add(remoteId)
                }
            }
        }

        fun relocate(from: File, to: File, moved: Map<String, String>) {
            val owner = binding ?: return
            if (atPath.isEmpty()) return
            val paths = if (moved.isEmpty()) atPath.keys.toList() else moved.keys.map { File(from, it) }
            val changes = mutableMapOf<String, Pair<File, File>>()
            for (old in paths) {
                val candidates = atPath[old] ?: continue
                val file = relocatedFile(old, from, to, moved) ?: continue
                val remoteId = identities[CloudRemovalLedger.fileIdentity(file) ?: continue] ?: continue
                if (remoteId in candidates) changes[remoteId] = old to file
            }
            if (changes.isEmpty() || CloudAlbumBindings.find(albumId) != owner) return
            val saved = ConfigManager.updateMediaSyncState(owner.accountId) { state ->
                for ((remoteId, pair) in changes) {
                    val (old, file) = pair
                    val uri = state.downloadedLocations[remoteId] ?: continue
                    if (File(pathKeyOf(context, uri)) != old) continue
                    state.downloadedLocations[remoteId] = Uri.fromFile(file).toString()
                    atPath[old]?.remove(remoteId)
                    atPath.getOrPut(file) { mutableSetOf() }.add(remoteId)
                }
            }
            if (!saved) throw java.io.IOException("云端副本的本机位置未保存，待重新核对")
        }
    }

    internal fun relocatedFile(old: File, from: File, to: File, moved: Map<String, String>): File? {
        if (old.parentFile != from) return null
        val name = if (moved.isEmpty()) old.name else moved[old.name] ?: return null
        if (!isSafeCloudComponent(name)) return null
        return File(to, name)
    }

    internal fun recordLocation(accountId: String, remoteId: String, file: File): Boolean =
        ConfigManager.updateMediaSyncState(accountId) { state ->
            state.downloadedIds.add(remoteId)
            state.downloadedLocations[remoteId] = Uri.fromFile(file).toString()
        }

    /**
     * 记录"这个 remoteId 下载到了本机哪个地址"，供 [backfillKnownLocal] 与释放时按路径找 remoteId。
     * 与 `downloadedIds` 同步维护；**这是本机缓存**，可清可重算，不参与跨设备。
     */
    suspend fun rememberDownloadLocation(remoteId: String, localUri: Uri) {
        rememberDownloadLocations(mapOf(remoteId to localUri.toString()))
    }

    /**
     * 批量记录落点（批量下载后**一次**读写整份状态文件，取代逐张 2 次读写的旧做法）。
     *
     * `downloadedIds` 与 `downloadedLocations` 是同一个状态文件的字段：一次 read → 合并两者 →
     * 一次 write。@param locations remoteId → 本地 uri 字符串
     * @return 实际写入条数
     */
    suspend fun rememberDownloadLocations(locations: Map<String, String>, accountId: String? = null): Int =
        withContext(Dispatchers.IO) {
            val valid = locations.filterKeys { it.isNotBlank() }
            if (valid.isEmpty()) return@withContext 0
            // 事务写：只改 downloadedIds/downloadedLocations，不覆盖别的写方（清单刷新/接入进度）。
            val ok = ConfigManager.updateMediaSyncState(accountId) { state ->
                for ((remoteId, uri) in valid) {
                    state.downloadedIds.add(remoteId)
                    state.downloadedLocations[remoteId] = uri
                }
            }
            if (ok) valid.size else 0
        }

    /**
     * 把任意媒体地址归一成"磁盘路径"键（去 file://、去查询串），供落点/路径比对。
     *
     * `file://` 与裸路径直接返回；`content://` 走 [MediaAddressUtils.resolveFilePath] 反查真实路径
     * ——下载落点是 `file://`、入库后媒体库给 `content://`，两者必须还原到同一路径才能配对。
     * 反查不到（如文件已删）时退回原串，宁可配不上也不误配。
     */
    fun pathKeyOf(context: Context, uriString: String): String {
        if (uriString.startsWith("/")) return uriString
        if (uriString.startsWith("file://")) return Uri.parse(uriString).path ?: uriString
        val path = runCatching {
            MediaAddressUtils.resolveFilePath(context, Uri.parse(uriString))
        }.getOrNull()
        return path?.removePrefix("file://")?.substringBefore('?') ?: uriString
    }

    /**
     * 纯函数：挑出需要写 cloudId 的身份卡。命中条件 = 地址槽归一键在 [addressByKey] 里，且尚未写过同一地址。
     * @return (hash, cloudAddress) 待写列表
     */
    internal fun matchIdentities(
        identities: List<Pair<String, TagData.ImageIdentity>>,
        addressByKey: Map<String, String>,
        keyOf: (TagData.ImageIdentity) -> String?
    ): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for ((hash, identity) in identities) {
            val key = keyOf(identity) ?: continue
            val address = addressByKey[key] ?: continue
            if (identity.cloudId == address) continue
            out.add(hash to address)
        }
        return out
    }
}
