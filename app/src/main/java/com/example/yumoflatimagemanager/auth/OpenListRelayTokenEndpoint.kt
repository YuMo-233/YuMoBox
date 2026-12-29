package com.example.yumoflatimagemanager.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** OpenList 公共令牌刷新服务默认地址（官方文档 doc.oplist.org/guide/drivers/aliyundrive_open 确认）。 */
const val DEFAULT_OPENLIST_RELAY_URL = "https://api.oplist.org/alicloud/renewapi"

/** 中继响应未带 expires_in 时采用的默认有效期（秒），与官方端点一致取 2 小时。 */
private const val RELAY_DEFAULT_EXPIRES_SECONDS = 2 * 60 * 60L

/** 默认 driver_txt：二维码登录产出的 OpenAPI refresh_token 走 alicloud_qr 通道。 */
private const val RELAY_DEFAULT_DRIVER_TXT = "alicloud_qr"

/**
 * OpenList 公共令牌刷新服务（第三方中继，免注册）。
 *
 * 与 [HttpAliyunTokenEndpoint] 的区别：官方端点走开放平台 OAuth，需注册应用（client_id + client_secret），
 * 而个人开发者注册已于 2025-07 停止；中继端点直接拿 refresh_token 换新的 access_token，无需注册。
 *
 * 风险（务必告知用户）：refresh_token 会交给第三方服务器（api.oplist.org），不在官方服务条款支持范围内，
 * 且公共服务可能失效或收费——失败时按可重试失败显式上报，不静默、不假装成功。
 *
 * 接口（OpenList aliyundrive_open 驱动 online 模式）：
 *   GET {relayUrl}?refresh_ui={refresh_token}&server_use=true&driver_txt=alicloud_qr
 *   返回：{"refresh_token": "...", "access_token": "...", "text": "错误信息(可空)"}
 */
class OpenListRelayTokenEndpoint(
    private val client: OkHttpClient = defaultClient(),
    private val relayUrl: String = DEFAULT_OPENLIST_RELAY_URL,
    private val driverTxt: String = RELAY_DEFAULT_DRIVER_TXT
) : AliyunTokenEndpoint {

    override suspend fun refresh(refreshToken: String): AliyunTokenEndpointResult =
        withContext(Dispatchers.IO) {
            try {
                val url = buildRelayUrl(relayUrl, refreshToken)
                val request = Request.Builder().url(url).get().build()
                client.newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        // 公共服务器故障/失效/限流：按可重试失败处理，交端点池冷却，不静默吞掉。
                        return@withContext AliyunTokenEndpointResult.TransientFailure("http_" + response.code)
                    }
                    parseRelayResponse(raw)
                }
            } catch (e: IOException) {
                AliyunTokenEndpointResult.TransientFailure("io")
            } catch (e: Exception) {
                AliyunTokenEndpointResult.TransientFailure("parse")
            }
        }

    internal fun buildRelayUrl(base: String, refreshToken: String): String {
        val encoded = URLEncoder.encode(refreshToken, "UTF-8")
        return "$base?refresh_ui=$encoded&server_use=true&driver_txt=$driverTxt"
    }

    internal fun parseRelayResponse(body: String): AliyunTokenEndpointResult {
        val json = JSONObject(body)
        val errorMessage = json.optString("text")
        val accessToken = json.optString("access_token")
        val rotatedRefresh = json.optString("refresh_token")
        if (accessToken.isBlank() || rotatedRefresh.isBlank()) {
            // 中继返回空令牌：refresh_token 无效，或中继服务故障。
            val reason = errorMessage.ifBlank { "empty_token" }
            return AliyunTokenEndpointResult.TransientFailure("relay:$reason")
        }
        val rawExpires = json.optLong("expires_in", 0L)
        val expiresIn = if (rawExpires > 0L) rawExpires else RELAY_DEFAULT_EXPIRES_SECONDS
        return AliyunTokenEndpointResult.Success(accessToken, rotatedRefresh, expiresIn)
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
