package com.example.yumoflatimagemanager.auth

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 刷新令牌的网络调用契约（单测注入假实现，不触网）。
 */
fun interface AliyunTokenRefresher {
    /**
     * 用候选源 [endpoint] 刷新 [refreshToken]。
     * 401/403 → [AliyunRefreshResult.Unauthorized]；5xx/网络 → [AliyunRefreshResult.Unavailable]。
     */
    suspend fun refresh(endpoint: String, refreshToken: String): AliyunRefreshResult
}

sealed class AliyunRefreshResult {
    data class Refreshed(
        val accessToken: String,
        val refreshToken: String,
        val expiresAtMillis: Long,
    ) : AliyunRefreshResult()

    /** 凭证已被服务端拒绝（过期/撤销），需重新扫码。 */
    object Unauthorized : AliyunRefreshResult()

    /** 站点暂时不可用（5xx / 网络），可重试。 */
    data class Unavailable(val statusCode: Int) : AliyunRefreshResult()
}

/**
 * 阿里云盘开放平台 token 刷新（HTTPS，公开 endpoint）。
 * 只内置端点列表，不内置 AppSecret：refresh_token 本身即是用户授权后的凭证，
 * 刷新走 refresh_token 换 access_token 的 grant_type=refresh_token 流程。
 */
class HttpAliyunTokenRefresher : AliyunTokenRefresher {
    override suspend fun refresh(endpoint: String, refreshToken: String): AliyunRefreshResult {
        val url = if (endpoint.endsWith("/oauth/token")) endpoint else endpoint.trimEnd('/') + "/oauth/token"
        return runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            conn.outputStream.use { os ->
                val body = "grant_type=refresh_token&refresh_token=" +
                    URLEncoder.encode(refreshToken, "UTF-8")
                os.write(body.toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                conn.disconnect()
                parseRefresh(raw)
            } else {
                conn.disconnect()
                if (code == 401 || code == 403) AliyunRefreshResult.Unauthorized
                else AliyunRefreshResult.Unavailable(code)
            }
        }.getOrElse { AliyunRefreshResult.Unavailable(-1) }
    }

    private fun parseRefresh(raw: String): AliyunRefreshResult = runCatching {
        val map = com.example.yumoflatimagemanager.auth.parseJsonMap(raw) ?: return AliyunRefreshResult.Unavailable(-2)
        val access = map["access_token"] as? String
        val refresh = map["refresh_token"] as? String
        val expiresIn = (map["expires_in"] as? Number)?.toLong()
        if (access == null || refresh == null || expiresIn == null) {
            AliyunRefreshResult.Unavailable(-3)
        } else {
            AliyunRefreshResult.Refreshed(access, refresh, System.currentTimeMillis() + expiresIn * 1000L)
        }
    }.getOrElse { AliyunRefreshResult.Unavailable(-4) }
}
