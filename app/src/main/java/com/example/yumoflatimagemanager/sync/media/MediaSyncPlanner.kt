package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CachedCloudImage

/** 名字只用于检测占位冲突。目录清单没有单项永久删除凭据，不能触发跟删。 */
object MediaSyncPlanner {
    sealed class Plan {
        data class Upload(val name: String, val localCaptureMillis: Long) : Plan()
        data class Download(val name: String, val remoteId: String, val remoteCaptureMillis: Long) : Plan()
        data class DeleteRemote(val name: String, val remoteId: String) : Plan()
        data class DeleteLocal(val name: String, val remoteId: String) : Plan()
    }

    @Suppress("UNUSED_PARAMETER") // 保留旧调用参数，完整清单也不能证明删除。
    fun plan(
        local: Map<String, Long>,
        remote: Map<String, CachedCloudImage>,
        albumReleased: Boolean,
        autoDownloadCloudOnly: Boolean,
        localRemoteIds: Map<String, String> = emptyMap(),
        remoteAuthoritative: Boolean = false,
        localOnDiskNames: Set<String> = emptySet(),
        tombstonedNames: Set<String> = emptySet(),
        blockedIds: Set<String> = emptySet(),
        ambiguousNames: Set<String> = emptySet()
    ): List<Plan> {
        val knownIds = localRemoteIds.values.toSet()
        val result = mutableListOf<Plan>()
        for (name in (local.keys + remote.keys).toSortedSet()) {
            if (name in ambiguousNames || name in tombstonedNames) continue
            val l = local[name]
            val r = remote[name]
            when {
                // 已有关联但缺少清单条目，也可能是改名、缺页、离线或正在迁移。
                l != null && r == null && name !in localRemoteIds -> result.add(Plan.Upload(name, l))
                l == null && r != null && !albumReleased && autoDownloadCloudOnly &&
                    name !in localOnDiskNames && r.remoteId.isNotBlank() &&
                    r.remoteId !in knownIds && r.remoteId !in blockedIds ->
                    result.add(Plan.Download(name, r.remoteId, r.captureMillis))
                // 同名不授权覆盖。已确认的同一副本无需传输，冲突由上层提示核对。
            }
        }
        return result
    }
}
