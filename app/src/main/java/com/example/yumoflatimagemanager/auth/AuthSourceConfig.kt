package com.example.yumoflatimagemanager.auth

import android.content.Context
import com.example.yumoflatimagemanager.R
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

/**
 * 候选授权源配置（Item 386/388）。
 * 初始随包 res/raw，运行时可拉取更新（[mergeCandidates]），保证旧版装上去也能自动获取新端点。
 * **不内置 AppSecret、不内置社区 key pair 的 secret**，只内置公开端点列表。
 */
data class AuthSourceConfigEntry(
    val sourceId: String,
    val endpoint: String,
    val priority: Int = 100,
    val enabled: Boolean = true,
)

object AuthSourceConfig {
    private val MOSHI: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val LIST_TYPE = Types.newParameterizedType(List::class.java, AuthSourceConfigEntry::class.java)

    /**
     * 解析 res/raw 里的 JSON 数组为候选源列表。
     * 非法 / 空 → 空列表（调用方兜底）。
     */
    fun parse(json: String): List<AuthSourceCandidate> {
        if (json.isBlank()) return emptyList()
        val entries = runCatching { MOSHI.adapter<List<AuthSourceConfigEntry>>(LIST_TYPE).fromJson(json) }
            .getOrNull() ?: return emptyList()
        return entries.map { AuthSourceCandidate(it.sourceId, it.endpoint, it.priority, it.enabled) }
    }

    /**
     * 运行时更新：以 base 为基准，按 sourceId 用 update 覆盖/追加，返回合并后的候选集。
     * 旧源未被 update 命中时保留；排序按 priority 升序、sourceId 升序，便于断言。
     */
    fun mergeCandidates(
        base: List<AuthSourceCandidate>,
        update: List<AuthSourceCandidate>,
    ): List<AuthSourceCandidate> {
        val merged = LinkedHashMap<String, AuthSourceCandidate>()
        base.forEach { merged[it.sourceId] = it }
        update.forEach { merged[it.sourceId] = it }
        return merged.values.sortedWith(compareBy({ it.priority }, { it.sourceId }))
    }

    /** 从打包的 res/raw/auth_sources.json 读取候选集（缺失/异常 → 空）。 */
    fun loadDefault(context: Context): List<AuthSourceCandidate> = runCatching {
        val json = context.resources.openRawResource(R.raw.auth_sources)
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        parse(json)
    }.getOrElse { emptyList() }
}
