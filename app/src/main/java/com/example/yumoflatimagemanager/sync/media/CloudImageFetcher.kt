package com.example.yumoflatimagemanager.sync.media

import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.Options
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Coil 的 `yumocloud://` 加载器：把云图合成 uri 解析成云端缩略图。
 *
 * 这层是"表示方案 A"的关键——云图与本地图在 UI 里用同一套 `PixelArtAsyncImage` 渲染，
 * 无需改动网格/卡片；只是数据源从本地文件换成"先查缓存、再拉云端缩略图"。
 *
 * 由 `AppApplication` 注册进 Coil 的单例 ImageLoader。
 */
class CloudImageFetcher(
    private val data: Uri,
    private val options: Options
) : Fetcher {

    override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
        val ctx = options.context
        val ref = CloudUri.parse(data) ?: return@withContext null
        val eTag = CloudThumbIndex.eTagOf(ref)
        val file = CloudThumbCache.ensure(ctx, ref, eTag)
        if (file == null) return@withContext null
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return@withContext null
        DrawableResult(
            BitmapDrawable(ctx.resources, bmp),
            isSampled = false,
            dataSource = DataSource.DISK
        )
    }

    /** UI 传的 model 是 `ImageItem.uri`（Uri），故工厂按 Uri 类型注册。 */
    class Factory(@Suppress("unused") private val http: OkHttpClient) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (CloudUri.isCloud(data)) CloudImageFetcher(data, options) else null
    }
}

/** 每个账号独立替换索引。两个账号即使返回同一个文件 ID，也不能共用预览。 */
object CloudThumbIndex {
    private val tags = java.util.concurrent.ConcurrentHashMap<Pair<CloudProvider, String>, Map<String, String>>()

    fun update(provider: CloudProvider, accountId: String, idToETag: Map<String, String>) {
        tags[provider to accountId] = idToETag
    }

    fun eTagOf(ref: CloudRef): String = tags[ref.provider to ref.accountId]?.get(ref.remoteId).orEmpty()
}
