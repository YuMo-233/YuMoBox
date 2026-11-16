package com.example.yumoflatimagemanager.feature.viewer

import com.example.yumoflatimagemanager.data.SortType

/**
 * 图片详情页"时间"行该显示哪种时间——**跟随打开查看器时所在相册的排序口径**。
 *
 * 存在理由（真机缺陷）：信息面板原先**写死**展示拍摄时间，而相册可能按修改/创建时间排序，
 * 于是"排序与显示时间不一致"（用户明确反馈）。纯函数，便于单测/变异。
 */
object ViewerTimePolicy {

    /** 时间行的语义（用于挑标签文案）。 */
    enum class TimeKind { CAPTURE, MODIFY, CREATE }

    /**
     * 按排序类型选时间字段。
     * - 修改时间排序 → 修改时间（缺则退拍摄/创建）
     * - 创建时间排序 → 创建时间（缺则退拍摄/修改）
     * - 其余（拍摄/名称/大小/随机/null）→ 拍摄时间（缺则退修改/创建）
     *
     * @return (用于展示的毫秒值, 语义)；三者皆缺时值为 null，语义按排序给默认。
     */
    fun resolve(
        sortType: SortType?,
        captureTime: Long?,
        modifyTime: Long?,
        createTime: Long?
    ): Pair<Long?, TimeKind> = when (sortType) {
        SortType.MODIFY_TIME -> (modifyTime ?: captureTime ?: createTime) to TimeKind.MODIFY
        SortType.CREATE_TIME -> (createTime ?: captureTime ?: modifyTime) to TimeKind.CREATE
        else -> (captureTime ?: modifyTime ?: createTime) to TimeKind.CAPTURE
    }
}
