package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.utils.MediaAddressUtils
import com.example.yumoflatimagemanager.utils.VideoIdentityUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把「云图门牌号」（`yumocloud://<remoteId>`）写进标签身份卡的 `cloudId` 槽（阶段二，ADR 0031 决策#2）。
 *
 * **存在理由（缺了会真丢标签）**：标签档案认图靠"内容哈希 + 三个地址槽"。云图本机无文件、算不出内容
 * 哈希；一旦本地文件被"释放空间"删除，`uri`/`path` 两个槽全变死槽，唯一还能证明"这张图就是标签里那张"
 * 的线索只剩 `cloudId`。此前 `cloudId` 在生产代码里**从未被写过**，于是"标签 + 释放空间"会静默丢标签
 * （见 [com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine] 三段式的地址阶段）。
 *
 * **关联只认内容哈希，绝不认文件名/字节大小**（ADR 0031：身份 = 不可变事实，名字/大小只是线索）。
 * 因此唯一可靠的登记时机是"本机真的有这个文件"——那是唯一能算出与档案一致内容哈希的时刻：
 * 打标签前下载、接入上传、按需下载、固定到本机。存量图（本地已删）在本机重新出现前无法登记。
 */
object CloudTagLinker {

    private const val TAG = "CloudTagLinker"

    /**
     * 本机有真实文件时登记云图门牌号。
     * @return 被更新的标签文件数（0 = 该图未被任何标签收录，或哈希算不出）
     */
    suspend fun linkLocalToRemote(
        context: Context,
        localUri: Uri,
        remoteId: String,
        isVideo: Boolean,
        size: Long
    ): Int = withContext(Dispatchers.IO) {
        if (remoteId.isBlank()) return@withContext 0
        val hash = runCatching {
            VideoIdentityUtils.identityOf(context, localUri, isVideo, size)
        }.getOrNull() ?: return@withContext 0
        recordCloudAddress(hash, remoteId)
    }

    /** 已直接持有内容哈希时登记（免一次重算）。 */
    suspend fun linkHashToRemote(hash: String, remoteId: String): Int = withContext(Dispatchers.IO) {
        recordCloudAddress(hash, remoteId)
    }

    /**
     * 记录"这个 remoteId 下载到了本机哪个地址"，供 [backfillKnownLocal] 在过滤前补登记。
     * 与 `downloadedIds` **同步维护**：两字段必须一致，否则重建云清单时云占位不会被过滤、
     * 与本地文件重复显示（同一张图既有 local 又有 cloud）。
     */
    suspend fun rememberDownloadLocation(remoteId: String, localUri: Uri) = withContext(Dispatchers.IO) {
        if (remoteId.isBlank()) return@withContext
        val state = ConfigManager.readMediaSyncState()
        state.downloadedIds.add(remoteId)
        state.downloadedLocations[remoteId] = localUri.toString()
        ConfigManager.writeMediaSyncState(state)
    }

    private fun recordCloudAddress(hash: String, remoteId: String): Int {
        if (remoteId.isBlank()) return 0
        val address = CloudUri.of(remoteId).toString()
        var changed = 0
        for (tagData in TagFileManager.getAllTags()) {
            val identity = tagData.images[hash] ?: continue
            if (identity.cloudId == address) continue
            tagData.recordAddress(hash, address)
            if (TagFileManager.writeTag(tagData)) changed++
        }
        if (changed > 0) Log.d(TAG, "登记云图槽：remoteId=$remoteId 更新 $changed 个标签")
        return changed
    }

    /**
     * 过滤启动时的"已知对应补登记"（**不联网、不按名/大小猜**）。
     *
     * 只处理"本地文件 ↔ remoteId 的对应关系已经确定"的项：`downloadedIds` 记录了本机下载过的 remoteId，
     * 但若某次下载后标签登记失败（如应用被杀），档案里可能仍缺 cloudId。此处在过滤前用**本地真实文件**
     * 重算一次内容哈希补登——对应关系来自 `downloadedIds`（一一对应），不是靠名字匹配。
     *
     * 由于 `downloadedIds` 只存 remoteId、不存本地路径，实际能补的只有"下载后又被标签补齐前"的窗口，
     * 故这里只做**轻量**尝试：对当前媒体列表中带已知 remoteId 的本地项补登。找不到对应则跳过。
     *
     * @return 本次新登记的身份卡数量
     */
    suspend fun backfillKnownLocal(context: Context, media: List<com.example.yumoflatimagemanager.data.ImageItem>): Int =
        withContext(Dispatchers.IO) {
            val locations = ConfigManager.readMediaSyncState().downloadedLocations
            if (locations.isEmpty()) return@withContext 0
            val localMedia = media.filterNot { it.isCloudOnly }
            val liveByKey = localMedia.associateBy { pathKeyOf(context, it.uri.toString()) }
            var total = 0
            for ((remoteId, localUri) in matchKnownLocationsByKey(locations, liveByKey.keys)) {
                val item = liveByKey[pathKeyOf(context, localUri)] ?: continue
                total += linkLocalToRemote(context, item.uri, remoteId, item.isVideo, item.size)
            }
            total
        }

    /**
     * 把任意媒体地址归一成"磁盘路径"键，供落点比对。
     *
     * 为什么需要：下载落点存的是 `file://` 路径（下载瞬间还没有 MediaStore 条目），
     * 而入库后媒体库给的是 `content://`。两者必须还原到同一路径才能配对——**靠路径而非名字**。
     * content:// 反查不到时退回原串（至少同形态能命中）。
     */
    fun pathKeyOf(context: Context, uriString: String): String {
        val plain = uriString.removePrefix("file://")
        if (plain != uriString) return plain.substringBefore('?')
        val path = runCatching {
            MediaAddressUtils.resolveFilePath(context, Uri.parse(uriString))
        }.getOrNull()
        return path?.removePrefix("file://")?.substringBefore('?') ?: uriString
    }

    /**
     * 纯函数：按"归一键"（磁盘路径）从"已知的 remoteId → 落点"里挑出**落点仍在当前媒体列表中**的对应关系。
     *
     * 只做路径等值判定，不做名字/大小匹配——保证补登记的是"当初下载下来的那个文件"，不会张冠李戴。
     * 归一（file:// ↔ content://）在调用方完成，这里只按传入的 key 集合比对。
     */
    internal fun matchKnownLocationsByKey(
        locations: Map<String, String>,
        liveKeys: Set<String>,
        keyOf: (String) -> String = { it.removePrefix("file://").substringBefore('?') }
    ): List<Pair<String, String>> =
        locations.entries
            .filter { keyOf(it.value) in liveKeys }
            .map { it.key to it.value }
}
