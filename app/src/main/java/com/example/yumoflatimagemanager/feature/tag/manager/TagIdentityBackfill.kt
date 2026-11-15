package com.example.yumoflatimagemanager.feature.tag.manager

import com.example.yumoflatimagemanager.data.model.TagData

/**
 * 标签身份的分级写回（**哈希 > 大小 > 地址**）。
 *
 * 单一事实源：过滤热路径（[com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine]）
 * 与地址校准（[TagAddressReconciler]）都在这里回填身份卡，避免两套账各写各的
 * （这正是"档案缺 size 补不上、每次过滤都重算哈希"的深层原因）。
 *
 * ## 分级规则（用户拍板）
 * - **哈希是唯一身份码**：只有哈希**已确认属于该身份**（调用方保证 `hash` 已是
 *   `tagData.images` 的键）才允许回填 `size` 与地址槽；
 * - **大小证据**可回填地址槽，但**不得**改哈希 key；
 * - **地址证据绝不回填哈希**。
 *
 * ## 红线
 * 本类**绝不新增 `images` 的 key**——只补已有身份卡的 `size`/槽位。任何"用地址或大小
 * 去造一条新身份"的写法都违反分级规则（地址会频繁变化，只有大小、哈希是稳定的）。
 */
object TagIdentityBackfill {

    /**
     * 哈希确认后的便利回填：补 `size` + 一个地址槽（幂等）。
     *
     * @param tagData 目标标签（调用方只传本轮筛选涉及的标签）
     * @param hash 已确认的内容哈希；**必须是 `tagData.images` 现有键**，否则直接不写
     * @param observedSize 观察到的大小，`null`/`<=0` 视为未知、不写
     * @param observedAddress 观察到的地址，空则不写
     * @return 是否真的发生了改动（false = 数据已完整，调用方无需写盘）
     */
    fun backfillConfirmed(
        tagData: TagData,
        hash: String,
        observedSize: Long?,
        observedAddress: String?
    ): Boolean {
        // 红线：哈希必须是现有身份键，绝不 getOrPut 造新卡
        val identity = tagData.images[hash] ?: return false
        var changed = writeSize(identity, observedSize)
        if (writeAddress(identity, observedAddress)) changed = true
        return changed
    }

    /**
     * 幂等写 `size`：仅当 `size > 0` 且与现值不同才写。
     * @return 是否写入
     */
    fun writeSize(identity: TagData.ImageIdentity, size: Long?): Boolean {
        if (size == null || size <= 0) return false
        if (identity.size == size) return false
        identity.size = size
        return true
    }

    /**
     * 幂等写地址槽：按地址形态分发（与 [TagData.recordAddress] 口径逐字一致），
     * 槽内值已相同则不写。
     * @return 是否写入
     */
    fun writeAddress(identity: TagData.ImageIdentity, address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return when (slotFor(address)) {
            Slot.CLOUD ->
                if (identity.cloudId == address) false else { identity.cloudId = address; true }
            Slot.URI ->
                if (identity.uri == address) false else { identity.uri = address; true }
            Slot.PATH ->
                if (identity.path == address) false else { identity.path = address; true }
        }
    }

    /** 地址形态 → 槽位（与 [TagData.recordAddress] 的分支逐字一致，便于单测锁定）。 */
    internal enum class Slot { CLOUD, URI, PATH }

    internal fun slotFor(address: String): Slot = when {
        address.startsWith("yumocloud://") -> Slot.CLOUD
        address.startsWith("content://") -> Slot.URI
        else -> Slot.PATH
    }
}
