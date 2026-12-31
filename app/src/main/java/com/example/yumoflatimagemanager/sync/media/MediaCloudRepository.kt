package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.data.CloudAlbumKey
import com.example.yumoflatimagemanager.data.CloudMediaSyncConfig
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudRef
import com.example.yumoflatimagemanager.data.effectiveSortConfigFor
import com.example.yumoflatimagemanager.media.CoverPicker
import com.example.yumoflatimagemanager.media.MediaContentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 主页只合并当前账号各自的云清单。启动、离线和网络刷新共用同一条出图路径。 */
class MediaCloudRepository(
    private val context: Context,
    private val mediaContentManager: MediaContentManager
) {
    suspend fun refresh(config: CloudMediaSyncConfig = ConfigManager.readCloudMediaSyncConfig()) {
        if (!config.enabled) {
            withContext(Dispatchers.Main) { mediaContentManager.clearCloudContent() }
            return
        }
        applyCachedForProbe()
        val accounts = withContext(Dispatchers.IO) { MediaCloudInventory.accounts(context) }
        for (account in accounts) {
            if (account.status != CloudAccountStatus.ACTIVE) continue
            if (MediaCloudInventory.refresh(context, account.id)) applyCachedForProbe()
        }
    }

    suspend fun applyCachedForProbe() {
        val (albums, images) = prepareCachedForProbe()
        withContext(Dispatchers.Main) { mediaContentManager.setCloudContent(albums, images) }
    }

    suspend fun prepareCachedForProbe(): Pair<List<Album>, Map<String, List<ImageItem>>> =
        withContext(Dispatchers.IO) {
            val albums = mutableListOf<Album>()
            val byAlbum = linkedMapOf<String, List<ImageItem>>()
            val sortConfigs = ConfigManager.readAlbumConfig().sortConfigs
            // snapshots 是 lookup 的批量版本，同时排除已取消、已登出和非当前落点。
            val snapshots = CloudAlbumBindings.snapshots().entries.groupBy { it.key.accountId }
            for (account in MediaCloudInventory.accounts(context)) {
                val entries = snapshots[account.id] ?: continue
                val locations = ConfigManager.readMediaSyncState(account.id).downloadedLocations
                val local = downloaded(locations)
                MediaCloudInventory.indexThumbnails(account, entries.map { it.value })
                for ((binding, album) in entries) {
                    val expected = CloudAlbumKey(account.provider, account.providerAccountId, binding.driveId)
                    if (binding.cloudAlbumId != expected.id) continue
                    val sort = effectiveSortConfigFor(sortConfigs, binding.albumId)
                    val card = cloudCard(binding, account.provider, album, local, sort) ?: continue
                    albums.add(card.first)
                    byAlbum[binding.cloudAlbumId] = card.second
                }
            }
            albums to byAlbum
        }

    private suspend fun downloaded(locations: Map<String, String>): Set<String> =
        DownloadLedgerCache.liveDownloadedRemoteIdsCached(context, locations) { location ->
            if (location.startsWith("file://")) Uri.parse(location).path else CloudTagLinker.pathKeyOf(context, location)
        }
}

/** 云卡和占位映射以云目录为键，图片归属则使用这台设备的逻辑相册 ID。 */
internal fun cloudCard(
    binding: CloudAlbumBinding,
    provider: CloudProvider,
    album: CachedCloudAlbum,
    downloaded: Set<String>,
    sort: SortConfig
): Pair<Album, List<ImageItem>>? {
    if (album.cloudDriveId != binding.driveId || CloudAlbumBindings.isDetached(binding.accountId, binding.driveId)) {
        return null
    }
    val media = album.images.filter {
        it.remoteId.isNotBlank() && MediaCloudInventory.isMedia(it.name) &&
            !CloudRemovalLedger.wasDeleted(binding.accountId, binding.driveId, it.remoteId)
    }
    // 仅剩目录、下级或文档不能恢复云卡。全部落地后仍需把真实云册信息交给本机卡。
    if (media.isEmpty()) return null
    val placeholders = media.mapNotNull { image ->
        if (binding.localAlbumId != null && image.remoteId in downloaded) return@mapNotNull null
        val ref = CloudRef(provider, binding.accountId, image.remoteId)
        MediaCloudScanner.toImageItem(image, binding.albumId).copy(
            id = "cloud_${CloudUri.format(ref)}",
            uri = CloudUri.of(ref)
        )
    }
    val card = Album(
        id = binding.cloudAlbumId,
        name = album.name,
        coverImage = R.drawable.ic_launcher_foreground,
        coverUri = CoverPicker.pickFirstCover(placeholders, sort),
        count = placeholders.size,
        type = AlbumType.CLOUD,
        sortConfig = sort,
        cloudDriveId = binding.driveId,
        localAlbumId = binding.localAlbumId
    )
    return card to placeholders
}
