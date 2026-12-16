package com.example.yumoflatimagemanager.graph

/**
 * Microsoft Graph JSON `$batch` 的**纯逻辑**辅助（便于单测/变异测试）：
 * 切批与按 id 归位。网络发送在 [GraphClientManager.batchRequests]。
 *
 * 关键事实（官方文档）：
 * - 单个 batch 最多 **20** 个子请求，超出需切成多批。
 * - 响应 `responses` 的**顺序与请求不一定一致**，必须按 `id` 关联（不能按位置）。
 * - 子请求各自算限流配额；批内某个子请求 429 不影响其它子请求的结果。
 */
object GraphBatch {

    /** Graph $batch 单批上限。 */
    const val MAX_SUB_REQUESTS = 20

    /** 把任意数量子请求切成 ≤[max] 一批的列表（保持原顺序）。 */
    fun <T> chunk(items: List<T>, max: Int = MAX_SUB_REQUESTS): List<List<T>> {
        if (items.isEmpty()) return emptyList()
        val size = max.coerceAtLeast(1)
        val out = ArrayList<List<T>>((items.size + size - 1) / size)
        var i = 0
        while (i < items.size) {
            val end = (i + size).coerceAtMost(items.size)
            out.add(items.subList(i, end))
            i = end
        }
        return out
    }

    /**
     * 按 `id` 把响应归位成 Map。丢弃 id 为空的响应（无法关联）。
     * 若同一 id 出现多次，后者覆盖前者（Graph 不应出现，防御性处理）。
     */
    fun correlate(responses: List<BatchSubResponseDto>): Map<String, BatchSubResponseDto> {
        val map = LinkedHashMap<String, BatchSubResponseDto>(responses.size)
        for (r in responses) {
            val id = r.id ?: continue
            map[id] = r
        }
        return map
    }
}