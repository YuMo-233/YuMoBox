package com.example.yumoflatimagemanager.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 阿里云盘**网页**令牌刷新端点（auth.aliyundrive.com/v2/account/token）。
 *
 * 与 [HttpAliyunTokenEndpoint]（开放平台 openapi.alipan.com，需注册应用的 client_secret）不同：
 * 网页端点认网页端 client_id [ALIYUN_WEB_CLIENT_ID]，配合 WebView 账号密码登录截获的网页 refresh_token
 * 即可续期，无需注册应用、无需扫码。探活确认：用假 refresh_token 打该端点返回
 * `InvalidParameter.RefreshToken`（说明端点活着且认该 client_id，仅因 token 假而拒）。
 *
 * 请求：POST https://auth.aliyundrive.com/v2/account/token
 * body：{"client_id":"25dzX3vbYqktVxyX","grant_type":"refresh_token","refresh_token":"..."}
 * 响应：{"access_token":"...","refresh_token":"...","expires_in":...}
 *
 * 风险：网页端点属灰色通道，官方可能无通知改版或收紧；refresh_token 轮换后由调用方负责存新值。
 */
class AliyunWebTokenEndpoint(
    private val client: OkHttpClient = OkHttpClient(),
    private val endpointUrl: String = DEFAULT_WEB_ENDPOINT_URL,
    private val clientId: String = ALIYUN_WEB_CLIENT_ID
) : AliyunTokenEndpoint {

    override suspend fun refresh(refreshToken: String): AliyunTokenEndpointResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(endpointUrl)
                .post(buildPayload(refreshToken).toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                parseResponse(response.code, response.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            AliyunTokenEndpointResult.TransientFailure(e.javaClass.simpleName.ifBlank { "io" })
        }
    }

    internal fun buildPayload(refreshToken: String): String =
        JSONObject()
            .put("client_id", clientId)
            .put("grant_type", "refresh_token")
            .put("refresh_token", refreshToken)
            .toString()

    internal fun parseResponse(code: Int, raw: String): AliyunTokenEndpointResult {
        val errorCode = runCatching { JSONObject(raw).optString("code") }.getOrDefault("")
        if (code != 200) {
            return if (code == 400 || code == 401 || errorCode in NEEDS_REAUTH_CODES) {
                AliyunTokenEndpointResult.NeedsReauth(errorCode.ifBlank { "http_$code" })
            } else {
                AliyunTokenEndpointResult.TransientFailure("http_$code")
            }
        }
        val json = runCatching { JSONObject(raw) }.getOrNull()
            ?: return AliyunTokenEndpointResult.TransientFailure("invalid_json")
        val accessToken = json.optString("access_token")
        val rotatedRefresh = json.optString("refresh_token")
        val expiresIn = json.optLong("expires_in", 0L)
        return if (accessToken.isBlank()) {
            AliyunTokenEndpointResult.TransientFailure("empty_access_token")
        } else {
            AliyunTokenEndpointResult.Success(accessToken, rotatedRefresh, expiresIn)
        }
    }

    companion object {
        /** 阿里云盘网页令牌刷新端点（与登录 WebView 同域体系）。 */
        const val DEFAULT_WEB_ENDPOINT_URL = "https://auth.aliyundrive.com/v2/account/token"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val NEEDS_REAUTH_CODES = setOf(
            "invalid_grant", "invalid_token", "refresh_token_expired", "RefreshTokenExpired", "InvalidParameter.RefreshToken"
        )
    }
}
