package com.example.yumoflatimagemanager.auth

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

/**
 * 从阿里云盘网页登录态取出的凭证。
 * [refreshToken] 滚动签发：每次刷新后旧值失效，须覆盖写回。
 */
data class AliyunCredential(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMillis: Long,
    val userId: String? = null,
)

/**
 * 解析网页端返回的登录态 JSON（容错：字段缺失/非法返回 null）。
 * 支持 {"access_token","refresh_token","expires_in"} 以及 {"token_data": {...}} 包裹两种形态。
 */
fun parseAliyunLoginPayload(raw: String): AliyunCredential? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    return runCatching {
        val map = moshi().fromJson(text) ?: return null
        val inner = (map["token_data"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: map
        val access = (inner["access_token"] as? String) ?: return null
        val refresh = (inner["refresh_token"] as? String) ?: return null
        val expiresIn = (inner["expires_in"] as? Number)?.toLong() ?: return null
        val uid = (inner["uid"] as? String) ?: (inner["user_id"] as? Number)?.toString()
        AliyunCredential(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMillis = System.currentTimeMillis() + expiresIn * 1000L,
            userId = uid,
        )
    }.getOrNull()
}

private val MOSHI: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
private val MAP_TYPE = Types.newParameterizedType(MutableMap::class.java, String::class.java, Any::class.java)

private fun moshi() = MOSHI.adapter<Map<String, Any>>(MAP_TYPE)
