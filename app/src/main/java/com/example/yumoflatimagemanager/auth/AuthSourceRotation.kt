package com.example.yumoflatimagemanager.auth

/**
 * 一个候选授权源的静态配置（运行时可更新，不写死安装包）。
 */
data class AuthSourceCandidate(
    val sourceId: String,
    val endpoint: String,
    val priority: Int = 100,
    val enabled: Boolean = true,
)

/**
 * 单源的运行时健康状态：连续失败次数 + 冷却到期时刻 + 最近错误。
 */
data class AuthSourceRuntime(
    val failures: Int = 0,
    val cooldownUntilMillis: Long = 0L,
    val lastError: String? = null,
) {
    fun coolingDown(nowMillis: Long): Boolean = cooldownUntilMillis > nowMillis
}

/**
 * 多站点自动轮换（Item 386/388）：每账号维护一组候选源 + 各自冷却状态。
 *
 * - 按优先级（priority 小者先）挑一个当前可用且启用的源；
 * - 失败 → [onFailure] 记一次失败并按指数退避冷却；
 * - 成功 → [onSuccess] 清零冷却，恢复回高优先源；
 * - 全部启用源都冷却中 → [allCoolingDown] 为 true，上层据此显式引导重新扫码。
 *
 * 纯逻辑：时钟与退避曲线可注入，便于单测写死断言。
 */
class AuthSourceRotation(
    candidates: List<AuthSourceCandidate>,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val backoffMs: (Int) -> Long = { AuthSourceRotation.exponentialBackoff(it) },
) {
    private val byId = LinkedHashMap<String, AuthSourceCandidate>()
    private val runtime = LinkedHashMap<String, AuthSourceRuntime>()

    init {
        candidates.forEach { byId[it.sourceId] = it }
    }

    val candidates: List<AuthSourceCandidate> get() = byId.values.toList()

    fun candidate(sourceId: String): AuthSourceCandidate? = byId[sourceId]

    /**
     * 运行时更新候选集：按 sourceId 合并（保留既有源、替换被更新的、追加新源），
     * 保证旧版装上去也能在运行时自动获取新端点。
     */
    fun replaceCandidates(updated: List<AuthSourceCandidate>) {
        updated.forEach { byId[it.sourceId] = it }
        runtime.keys.retainAll(byId.keys)
    }

    /** 按优先级取当前可用的启用源；无可用返回 null。 */
    fun nextAvailable(nowMillis: Long = clock()): AuthSourceCandidate? =
        byId.values
            .filter { it.enabled }
            .filter { available(it.sourceId, nowMillis) }
            .minByOrNull { it.priority }

    private fun available(sourceId: String, nowMillis: Long): Boolean =
        runtime[sourceId]?.cooldownUntilMillis?.let { it <= nowMillis } ?: true

    fun isCoolingDown(sourceId: String, nowMillis: Long = clock()): Boolean =
        runtime[sourceId]?.coolingDown(nowMillis) ?: false

    /** 成功：清零该源失败与冷却。 */
    fun onSuccess(sourceId: String) {
        runtime[sourceId] = AuthSourceRuntime()
    }

    /** 失败：失败计数 +1，按指数退避设冷却到期时刻，返回新状态。 */
    fun onFailure(sourceId: String, reason: String): AuthSourceRuntime {
        val failures = (runtime[sourceId]?.failures ?: 0) + 1
        val until = clock() + backoffMs(failures)
        val rt = AuthSourceRuntime(failures, until, reason)
        runtime[sourceId] = rt
        return rt
    }

    /** 源级健康状态。 */
    fun health(sourceId: String, nowMillis: Long = clock()): AuthSourceHealth {
        val rt = runtime[sourceId] ?: return AuthSourceHealth.Available
        if (rt.cooldownUntilMillis > nowMillis) {
            return AuthSourceHealth.CoolingDown(rt.cooldownUntilMillis, rt.lastError ?: "失败")
        }
        return AuthSourceHealth.Available
    }

    /** 全部启用源都冷却中。 */
    fun allCoolingDown(nowMillis: Long = clock()): Boolean =
        byId.values.filter { it.enabled }.all {
            (runtime[it.sourceId]?.cooldownUntilMillis ?: 0L) > nowMillis
        }

    fun enabledCount(): Int = byId.values.count { it.enabled }

    companion object {
        const val BASE_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 60_000L

        /** 指数退避：base * 2^(failures-1)，封顶 [MAX_BACKOFF_MS]。 */
        fun exponentialBackoff(failures: Int): Long {
            if (failures <= 0) return 0L
            val raw = BASE_BACKOFF_MS * (1L shl (failures - 1))
            return raw.coerceAtMost(MAX_BACKOFF_MS)
        }
    }
}
