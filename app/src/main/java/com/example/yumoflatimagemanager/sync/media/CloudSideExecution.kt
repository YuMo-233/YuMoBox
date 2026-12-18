package com.example.yumoflatimagemanager.sync.media

import android.util.Log
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.ImageItem

/** 「移动/复制」里**源云端那份**的处置方式。 */
internal enum class CloudSourceDisposition {
    /** 复制：源云端保持原样（复制后两边都在）。 */
    KEEP,
    /** 目标已接入云端：云端 move 到目标云端目录。 */
    MOVE_TO_CLOUD_TARGET,
    /** 目标纯本地相册：**删除源云端那份**（真移动：源必须消失）。 */
    DELETE_SOURCE
}

/**
 * 纯函数：这次操作对源云端那份的处置。这是「**移动=源消失，复制=两边都在**」的单一判据。
 * - 复制恒 [CloudSourceDisposition.KEEP]（复制路径从不调用云端收尾）；
 * - 移动：目标是云端相册（纯云 / 已接入云）→ [CloudSourceDisposition.MOVE_TO_CLOUD_TARGET]，否则 → [CloudSourceDisposition.DELETE_SOURCE]。
 */
internal fun cloudSourceDispositionFor(isCopy: Boolean, targetCloudLinked: Boolean): CloudSourceDisposition = when {
    isCopy -> CloudSourceDisposition.KEEP
    targetCloudLinked -> CloudSourceDisposition.MOVE_TO_CLOUD_TARGET
    else -> CloudSourceDisposition.DELETE_SOURCE
}

/** [executeCloudSide] 的结果：Outcome 里的三个计数 + 已处理成功的 remoteId（供清落点/摘占位/刷新）。 */
internal data class CloudSideExecution(
    val moved: Int,
    val deleted: Int,
    val failed: Int,
    val doneIds: Set<String>
)

/**
 * 云端侧**执行**：按 [disposition] 决定「云端 move」还是「删源」。
 * 抽成带注入网关的独立函数，是为了让单测能断言**调用次数与参数**（断言语义，而不是「调用过」）。
 * @param targetFolderId 目标云端目录 id（仅 MOVE_TO_CLOUD_TARGET 用；null = 解析失败 → 整批记失败）。
 * @param token 已获取的登录态（空则由调用方提前返回）。
 * @param taken 目标云端相册已占用的文件名（重名时改名落位），原地更新。
 * @param cachedById remoteId → 云端缓存条目（移动后按原值回写修改时间）。
 * @param onItemDone 每处理完一项回调（进度条）。
 */
internal suspend fun executeCloudSide(
    resolved: List<Pair<ImageItem, String>>,
    targetAlbumName: String,
    disposition: CloudSourceDisposition,
    targetFolderId: String?,
    gateway: CloudMoveGateway,
    token: String,
    taken: MutableSet<String> = mutableSetOf(),
    cachedById: Map<String, CachedCloudImage> = emptyMap(),
    onItemDone: () -> Unit = {}
): CloudSideExecution {
    if (disposition == CloudSourceDisposition.KEEP) return CloudSideExecution(0, 0, 0, emptySet())
    var moved = 0
    var deleted = 0
    var failed = 0
    val doneIds = mutableSetOf<String>()
    when (disposition) {
        CloudSourceDisposition.KEEP -> Unit
        CloudSourceDisposition.MOVE_TO_CLOUD_TARGET -> {
            if (targetFolderId == null) {
                Log.w(CLOUD_SIDE_TAG, "无法解析/创建目标云端目录 $targetAlbumName，云端移动全失败")
                return CloudSideExecution(0, 0, resolved.size, emptySet())
            }
            for ((img, remoteId) in resolved) {
                val baseName = img.name ?: "moved_${remoteId.hashCode()}.jpg"
                val finalName = CloudMediaMover.uniqueName(baseName, taken)
                val r = gateway.moveItem(token, remoteId, targetFolderId, finalName.takeIf { it != baseName })
                if (r.ok) {
                    taken.add(finalName); doneIds.add(remoteId); moved++
                    runCatching {
                        CloudMediaMover.restoreTimesAfterMove(gateway, token, remoteId, cachedById[remoteId])
                    }
                } else {
                    Log.w(CLOUD_SIDE_TAG, "云端移动失败 $remoteId: ${r.code} ${r.message}"); failed++
                }
                onItemDone()
            }
        }
        CloudSourceDisposition.DELETE_SOURCE -> {
            for ((_, remoteId) in resolved) {
                val r = gateway.deleteItem(token, remoteId)
                if (r.ok) {
                    doneIds.add(remoteId); deleted++ // 404 也算成功（幂等）
                } else {
                    Log.w(CLOUD_SIDE_TAG, "删除源云端文件失败 $remoteId: ${r.code} ${r.message}"); failed++
                }
                onItemDone()
            }
        }
    }
    return CloudSideExecution(moved, deleted, failed, doneIds)
}

private const val CLOUD_SIDE_TAG = "CloudMediaMover"
