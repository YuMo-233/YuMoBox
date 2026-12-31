package com.example.yumoflatimagemanager.data

/** 本机名单和云端标记之间的纯转换。只接受明确的身份映射，未知旧 ID 留在本机。 */
internal data class AlbumPrivacy(
    val local: SecurityConfig,
    val shared: SharedAlbumPrivacy,
    val bindings: AlbumBindingState
) {
    private fun localId(id: String) = bindings.localIds[id] ?: id

    fun stored() = DevicePrivacy(
        local.isSecureModeEnabled, local.privateAlbumIds, local.pendingPublicAlbumIds, shared, bindings
    )

    /** 云端只有标记，本机绑定后对调用方统一呈现本机 ID。 */
    fun view(): SecurityConfig {
        val active = shared.marks.filter { (id, mark) -> mark.isPrivate && id !in bindings.detached }.keys
        val pending = local.pendingPublicAlbumIds.map(::localId).distinct()
        return SecurityConfig(
            isSecureModeEnabled = local.isSecureModeEnabled,
            privateAlbumIds = (local.privateAlbumIds + active + pending).map(::localId).distinct(),
            pendingPublicAlbumIds = pending
        )
    }

    /** 本机确认取消时才移除 pending。单独改开关不会把等待确认的标记传回云端。 */
    fun edit(request: SecurityConfig, now: Long): AlbumPrivacy {
        val byLocal = bindings.localIds.entries.associate { (cloud, local) -> local to cloud }
        val requested = request.privateAlbumIds.mapTo(linkedSetOf(), ::localId)
        val pending = request.pendingPublicAlbumIds.map(::localId).distinct().filter { it in requested }
        val marks = shared.marks.toMutableMap()
        val localOnly = mutableListOf<String>()
        for (id in requested) {
            if (id in pending) continue
            val cloud = byLocal[id] ?: id.takeIf { CloudAlbumKey.parse(it) != null }
            if (cloud == null || cloud in bindings.detached) {
                localOnly.add(id)
            } else if (marks[cloud]?.isPrivate != true) {
                marks[cloud] = changed(marks[cloud], true, now)
            }
        }
        for ((id, mark) in shared.marks) {
            if (mark.isPrivate && id !in bindings.detached && localId(id) !in requested) {
                marks[id] = changed(mark, false, now)
            }
        }
        return copy(
            local = SecurityConfig(request.isSecureModeEnabled, localOnly, pending),
            shared = SharedAlbumPrivacy(marks)
        )
    }

    /** 拒绝同一目录抢占其他本机相册、同一本机相册重复绑定，以及取消后的迟到写入。 */
    fun bind(cloudId: String, localId: String?, now: Long): AlbumPrivacy? {
        val previous = bindings.localIds[cloudId]
        val before = view()
        if (localId == null) {
            val detached = bindings.copy(
                localIds = bindings.localIds - cloudId,
                detached = bindings.detached + cloudId
            )
            // 解除关联时，已落到本机的私密相册继续保留本机标记。
            return copy(bindings = detached).edit(
                before.copy(privateAlbumIds = before.privateAlbumIds - cloudId), now
            )
        }
        if (cloudId in bindings.detached || previous != null && previous != localId) return null
        if (previous == localId) return this
        if (localId in bindings.localIds.values) return null
        val bound = bindings.copy(localIds = bindings.localIds + (cloudId to localId))
        return copy(bindings = bound).edit(before, now)
    }

    /** 只供已核对源和目标落点的切主事务使用。旧端不能再凭迟到结果抢回绑定。 */
    fun transfer(source: String, target: String, now: Long): AlbumPrivacy? {
        if (source == target || target in bindings.detached) return null
        if (source in bindings.detached || target in bindings.localIds) return null
        val localId = bindings.localIds[source]
        val ids = bindings.localIds.toMutableMap()
        ids.remove(source)
        if (localId != null) ids[target] = localId
        val marks = shared.marks.toMutableMap()
        val original = marks[source]
        if (original?.isPrivate == true) {
            marks[source] = changed(original, false, now)
            marks[target] = changed(marks[target], true, now)
        }
        return copy(
            bindings = AlbumBindingState(ids, bindings.detached + source),
            shared = SharedAlbumPrivacy(marks)
        )
    }

    /** 逐册合并，时间相同保留私密。远端取消不能越过本机的公开确认。 */
    fun merge(incoming: SharedAlbumPrivacy): AlbumPrivacy {
        val marks = shared.marks.toMutableMap()
        val pending = local.pendingPublicAlbumIds.toMutableSet()
        for ((id, remote) in incoming.marks) {
            val old = marks[id]
            if (old != null && (old.changedAt > remote.changedAt ||
                    old.changedAt == remote.changedAt && old.isPrivate)) continue
            marks[id] = remote
            val localId = bindings.localIds[id] ?: continue
            if (remote.isPrivate) pending.remove(localId)
            else if (old?.isPrivate == true) pending.add(localId)
        }
        return copy(
            local = local.copy(pendingPublicAlbumIds = pending.toList()),
            shared = SharedAlbumPrivacy(marks)
        )
    }

    private fun changed(old: PrivacyMark?, value: Boolean, now: Long): PrivacyMark =
        PrivacyMark(value, maxOf(now, (old?.changedAt ?: 0L) + 1))
}
