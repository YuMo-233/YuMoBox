package com.example.yumoflatimagemanager.data.model

/**
 * 标签回收站（tags_recycle）档案数据模型
 *
 * 删除图片时，将该图片哈希按所属标签归档，作为"图片存活状态"的延迟判定载体：
 * 复活窗口内图片重新出现（重新导入/复制品存活/云同步恢复）则标签关联保留，
 * 超时且图片确认不存在则从标签解绑。与标签文件（tag_{id}.json）一一对应，
 * 每标签一份档案文件 tag_{id}_recycle.json。
 */
data class TagRecycleData(
    var tagId: Long = 0,
    var entries: MutableList<RecycleEntry> = mutableListOf()
)

/**
 * 一条删除档案：记录被删除图片的内容哈希与其归档时间
 *
 * @param hash 图片 SHA-256 内容哈希（标签按内容哈希绑定，同内容复制品共享哈希）
 * @param mediaPath 归档时该图片的 URI/路径，用于诊断与兜底检查
 * @param deletedAtMillis 归档时间戳，过期判定 = now - deletedAtMillis >= TTL
 */
data class RecycleEntry(
    var hash: String = "",
    var mediaPath: String = "",
    var deletedAtMillis: Long = 0
)
