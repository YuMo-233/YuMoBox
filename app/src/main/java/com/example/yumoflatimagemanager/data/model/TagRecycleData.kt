package com.example.yumoflatimagemanager.data.model

import com.squareup.moshi.JsonClass

/**
 * 标签回收站（tags_recycle）档案数据模型
 *
 * 删除图片时，将该图片哈希按所属标签归档，作为"图片存活状态"的延迟判定载体：
 * 复活窗口内图片重新出现（重新导入/复制品存活/云同步恢复）则标签关联保留，
 * 超时且图片确认不存在则从标签解绑。与标签文件（tag_{id}.json）一一对应，
 * 每标签一份档案文件 tag_{id}_recycle.json。
 */
@JsonClass(generateAdapter = true)
data class TagRecycleData(
    var tagId: Long = 0,
    var entries: MutableList<RecycleEntry> = mutableListOf()
)

/**
 * 一条删除档案：记录被删除图片的内容哈希与其归档时间
 *
 * @param hash 图片 SHA-256 内容哈希（标签按内容哈希绑定，同内容复制品共享哈希）
 * @param mediaPath 归档时该图片的 URI/路径，用于诊断与兜底检查
 * @param deletedAt 人类可读归档时间，格式 "2026年9月15日8时"（到小时，无分秒）。
 *        存人类可读字符串而非毫秒时间戳：打开 JSON 即可读、可直接改，方便人工调试。
 *        过期判定 = now - 解析(deletedAt) >= TTL。旧数据（毫秒时间戳）读取时惰性迁移。
 */
@JsonClass(generateAdapter = true)
data class RecycleEntry(
    var hash: String = "",
    var mediaPath: String = "",
    var deletedAt: String? = null,
    /**
     * 归档时该文件的字节大小。存活判定用它把候选压到极少（同内容必同大小），
     * "库中无同大小候选"即构成内容已消失的确凿证据（见 ADR 0006）。
     * 老档案没有这一项 → 跳过不判死。
     */
    var fileSize: Long? = null
)