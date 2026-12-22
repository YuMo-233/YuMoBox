package com.example.yumoflatimagemanager.auth

/**
 * 阿里云盘令牌端点池（Item 388 第 3 步）。
 *
 * 一个有序端点列表，每个端点有**独立健康状态与优先级**：内置官方端点优先级最高，
 * 内置默认降级端点次之，用户自添端点可排后。按优先级取当前可用端点换令牌，
 * 当前端点失败（临时失败 / 需要重登）时自动切到下一个健康端点，端点冷却恢复后
 * 自动回到高优先级端点，不永久停在降级端点。
 *
 * 失败一律用状态表达，不抛异常；端点实现（[AliyunTokenEndpoint]）可注入，单测用假端点驱动。
 */
data class AliyunEndpointSpec(
    /** 端点稳定标识，用于状态说明与排查（如 "official" / "fallback" / 用户自添 id）。 */
    val id: String,
    /** 该端点的换令牌实现。 */
    val endpoint: AliyunTokenEndpoint,
    /** 优先级：值越小越优先；用户自添端点默认最低（排内置端点之后）。 */
    val priority: Int = DEFAULT_PRIORITY
) {
    init {
        require(id.isNotBlank()) { "端点 id 不能为空" }
    }

    companion object {
        /** 用户自添端点的默认优先级：排在内置端点之后。 */
        const val DEFAULT_PRIORITY = Int.MAX_VALUE
    }
}

/** 端点失败类型，决定该端点在池中的健康状态迁移。 */
enum class AliyunEndpointFailureKind {
    /** 临时失败：进冷却，冷却到期后自动恢复可用。 */
    TRANSIENT,
    /** 需要重新登录：标记失效，不再自动取用。 */
    NEEDS_REAUTH
}

/**
 * 端点池：有序端点 + 各自独立健康状态，按优先级选当前端点，失败自动切下一个，恢复后自动回切。
 * 不发真实网络请求，只做选择与状态维护；网络由注入的 [AliyunTokenEndpoint] 负责。
 */
class AliyunTokenEndpointPool(
    specs: List<AliyunEndpointSpec>,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val cooldownMillis: Long = AliyunPanAuthSource.DEFAULT_COOLDOWN_MS
) {
    /** 端点独立健康状态。 */
    enum class EndpointHealth {
        /** 健康：可直接取用。 */
        HEALTHY,
        /** 冷却：临时失败后暂时不可用，到期自动恢复。 */
        COOLDOWN,
        /** 失效：需要重新登录，不再自动取用。 */
        INVALID
    }

    /** 对外展示的单个端点状态。 */
    data class EndpointStatus(
        val id: String,
        val priority: Int,
        val health: EndpointHealth,
        val cooldownRemainingMillis: Long
    )

    private class State(val spec: AliyunEndpointSpec, val order: Int) {
        @Volatile var health: EndpointHealth = EndpointHealth.HEALTHY
        @Volatile var cooldownSinceMillis: Long = 0L
    }

    init {
        require(specs.isNotEmpty()) { "端点池不能为空" }
    }

    private val states: List<State> = specs.mapIndexed { index, spec -> State(spec, index) }
        .sortedWith(compareBy<State> { it.spec.priority }.thenBy { it.order })

    /** 按优先级取当前可用端点；冷却到期的端点视为已恢复，自动回切。 */
    fun selectEndpoint(): AliyunEndpointSpec? =
        states.firstOrNull { isSelectable(it) }?.spec

    /** 按优先级返回当前全部可用端点，供刷新时依次尝试。 */
    fun selectEndpointsInPriorityOrder(): List<AliyunEndpointSpec> =
        states.filter { isSelectable(it) }.map { it.spec }

    /**
     * 当前生效端点 id：有可用端点取最高优先级者；全不可用时返回最高优先级端点，
     * 用于显式说明正在使用 / 等待哪个端点。
     */
    val currentEndpointId: String
        get() = states.firstOrNull { isSelectable(it) }?.spec?.id ?: states.first().spec.id

    /** 是否有当前可用的端点。 */
    val hasSelectableEndpoint: Boolean
        get() = states.any { isSelectable(it) }

    /** 是否仍有处于冷却期的端点。 */
    val hasCoolingEndpoint: Boolean
        get() = states.any { it.health == EndpointHealth.COOLDOWN && cooldownRemainingMillis(it) > 0L }

    /** 是否所有端点都已判失效。 */
    val allEndpointsInvalid: Boolean
        get() = states.all { it.health == EndpointHealth.INVALID }

    /** 是否已有端点判失效（任一需要重登即视为需要重登，不伪装成临时失败）。 */
    val anyEndpointInvalid: Boolean
        get() = states.any { it.health == EndpointHealth.INVALID }

    /** 全部端点恢复健康（重新登录 / 登出后调用，让优先级重新生效）。 */
    fun reset() {
        states.forEach {
            it.health = EndpointHealth.HEALTHY
            it.cooldownSinceMillis = 0L
        }
    }

    /** 所有冷却端点中最长的剩余冷却时间，用于提示等待时长。 */
    fun maxCooldownRemainingMillis(): Long =
        states.filter { it.health == EndpointHealth.COOLDOWN }
            .maxOfOrNull { cooldownRemainingMillis(it) } ?: 0L

    /** 报告某端点失败：临时失败进冷却，需要重登则标记失效。 */
    fun reportFailure(endpointId: String, kind: AliyunEndpointFailureKind) {
        val state = states.firstOrNull { it.spec.id == endpointId } ?: return
        when (kind) {
            AliyunEndpointFailureKind.TRANSIENT -> {
                state.health = EndpointHealth.COOLDOWN
                state.cooldownSinceMillis = clock().coerceAtLeast(1L)
            }
            AliyunEndpointFailureKind.NEEDS_REAUTH -> state.health = EndpointHealth.INVALID
        }
    }

    /** 报告某端点换令牌成功：恢复健康，后续按优先级自动回切。 */
    fun reportSuccess(endpointId: String) {
        val state = states.firstOrNull { it.spec.id == endpointId } ?: return
        state.health = EndpointHealth.HEALTHY
        state.cooldownSinceMillis = 0L
    }

    fun snapshot(): List<EndpointStatus> = states.map {
        EndpointStatus(
            id = it.spec.id,
            priority = it.spec.priority,
            health = it.health,
            cooldownRemainingMillis = cooldownRemainingMillis(it)
        )
    }

    private fun isSelectable(state: State): Boolean =
        state.health != EndpointHealth.INVALID && cooldownRemainingMillis(state) <= 0L

    private fun cooldownRemainingMillis(state: State): Long {
        if (state.cooldownSinceMillis <= 0L) return 0L
        val elapsed = clock() - state.cooldownSinceMillis
        if (elapsed < 0L || elapsed >= cooldownMillis) return 0L
        return cooldownMillis - elapsed
    }

    companion object {
        /** 内置官方端点 id。 */
        const val OFFICIAL_ENDPOINT_ID = "official"
        /** 内置默认降级端点 id。 */
        const val FALLBACK_ENDPOINT_ID = "fallback"
        /** 内置网页令牌端点 id：认网页端 client_id，与登录同源，免注册。 */
        const val WEB_ENDPOINT_ID = "web"
        /** 内置 OpenList 公共中继端点 id：作为兜底，需 OpenAPI refresh_token。 */
        const val RELAY_ENDPOINT_ID = "openlist_relay"

        /**
         * 内置网页令牌端点（优先级最高）：认网页端 client_id，与登录同源，免注册、无需扫码。 */
        fun webEndpointSpec(): AliyunEndpointSpec =
            AliyunEndpointSpec(
                id = WEB_ENDPOINT_ID,
                endpoint = AliyunWebTokenEndpoint(),
                priority = 0
            )

        /**
         * 内置 OpenList 公共令牌刷新服务（第三方中继，兜底）。
         *
         * 官方 OpenAPI 端点（[OFFICIAL_ENDPOINT_ID] / [FALLBACK_ENDPOINT_ID]）需注册应用
         * （client_id + client_secret），个人开发者注册已停止；中继端点直接拿 refresh_token 换新的
         * access_token，作为用户日后提供 OpenAPI refresh_token 时的兜底通道。
         *
         * 注意：refresh_token 会交给第三方服务器（api.oplist.org），请知悉风险。 */
        fun relayEndpointSpec(): AliyunEndpointSpec =
            AliyunEndpointSpec(
                id = RELAY_ENDPOINT_ID,
                endpoint = OpenListRelayTokenEndpoint(),
                priority = 3
            )

        /** 内置官方端点（优先级最高）。 */
        fun officialEndpointSpec(): AliyunEndpointSpec =
            AliyunEndpointSpec(
                id = OFFICIAL_ENDPOINT_ID,
                endpoint = HttpAliyunTokenEndpoint(),
                priority = 1
            )

        /** 内置默认降级端点（官方备用域名，优先级次之）。 */
        fun fallbackEndpointSpec(): AliyunEndpointSpec =
            AliyunEndpointSpec(
                id = FALLBACK_ENDPOINT_ID,
                endpoint = HttpAliyunTokenEndpoint(
                    endpointUrl = HttpAliyunTokenEndpoint.DEFAULT_FALLBACK_ENDPOINT_URL
                ),
                priority = 2
            )

        /**
         * 内置端点池：网页端点最高（与登录同源、免注册），官方 / 官方备用域名保留作降级，
         * OpenList 中继置末（兜底），用户自添端点追加在后。
         */
        fun builtInSpecs(): List<AliyunEndpointSpec> =
            listOf(webEndpointSpec(), officialEndpointSpec(), fallbackEndpointSpec(), relayEndpointSpec())
    }
}
