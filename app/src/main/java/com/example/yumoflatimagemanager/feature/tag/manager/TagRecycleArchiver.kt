package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.data.model.TagRecycleManager
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.utils.VideoIdentityUtils

/**
 * 删除图片时的标签回收站建档。
 *
 * 归属于**标签域**而非媒体文件域：它不改媒体文件，只改标签档案（tags_recycle）。
 *
 * 标签回收站时间窗口方案：删除图片（物理删除）后，把该图片的内容哈希按所属标签
 * 写入档案；TTL 内图片复活（重新导入/复制品存活/云同步恢复）则标签关联保留，
 * 超时由惰性回收检查确认图片不存在后自动解绑。TTL 设为 0 时跳过档案、立即解绑。
 *
 * 由 MainViewModel 创建，删除流程（DeleteOperations）通过回调触发，见 ADR 0022 ⑤3b。
 */
class TagRecycleArchiver(
    private val context: Context,
    private val tagRepo: TagRepository
) {

    private val tagFileManager = TagFileManager

    /**
     * 为即将被删除的图片建档。
     *
     * 必须在**文件真正删除之前**调用：建档依赖图片地址仍可解析（算哈希要读像素）。
     */
    suspend fun archiveDeletedImages(imagesToDelete: List<ImageItem>) {
        // 当前生效的失效时间（毫秒）：debug 分钟档优先于天档，0 表示立即解绑
        val ttlMillis = TagRecycleManager.currentTtlMillis()

        // 一次性取出所有标签（原实现每张图片都取一次）；没有任何标签时直接结束：
        // 没有标签就不存在"标签关联"，无需为任何图片计算哈希。
        val allTags = tagFileManager.getAllTags()
        if (allTags.isEmpty()) {
            Log.d(TAG, "没有任何标签，跳过删除建档（不计算哈希）")
            return
        }

        for (image in imagesToDelete) {
            try {
                // 预筛：只有"地址命中"的图片才可能属于某个标签——地址簿是内存数据、比对零成本，
                // 而计算哈希需要整图解码（昂贵）。原实现对所有图片无条件解码，无标签图片纯属白干。
                // 取舍：换机后地址失效的图片会被此处跳过、因而不建档，结果是标签里残留一个
                // 不可达身份（不丢标签关联本身）；该类残留由"媒体地址校准"统一负责。见 ADR 0005。
                val uriString = image.uri.toString()
                if (!addressHitsAnyTag(uriString, allTags)) {
                    Log.d(TAG, "地址未命中任何标签，跳过删除建档：$uriString")
                    continue
                }

                // 图片走 SHA-256 像素哈希；视频算不出像素哈希，改用"封面帧 dHash"作为内容身份（见 ADR 0006）
                val hash = VideoIdentityUtils.identityOf(context, image.uri, image.isVideo, image.size)
                    ?: continue

                if (ttlMillis <= 0) {
                    // TTL=0：删除后立即解绑，跳过档案直接按哈希从所有标签移除
                    tagRepo.removeHashFromAllTags(hash)
                } else {
                    // 归档：按该图当前所属标签写入回收站档案（每标签一份）
                    val matchedTags = allTags.filter { it.imageHashes.contains(hash) }
                    for (tagData in matchedTags) {
                        TagRecycleManager.addEntry(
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

    companion object {
        private const val TAG = "TagRecycleArchiver"

        /**
         * 地址是否命中任意标签。
         *
         * 三种地址形态都要看：hashToPathMap（媒体ID槽）、hashToFilePathMap（文件路径槽，安全模式等）、
         * mediaPaths（旧形态，视频等仍只在这里）。与取址方法保持一致。
         */
        fun addressHitsAnyTag(uriString: String, allTags: List<TagData>): Boolean {
            @Suppress("DEPRECATION", "kotlin:S1874")
            return allTags.any { tagData ->
                tagData.hashToPathMap.values.any { it == uriString } ||
                    tagData.hashToFilePathMap.values.any { it == uriString } ||
                    tagData.mediaPaths.any { it == uriString }
            }
        }
    }
}
