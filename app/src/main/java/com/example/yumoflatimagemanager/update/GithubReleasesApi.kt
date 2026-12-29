package com.example.yumoflatimagemanager.update

import android.util.Log
import com.example.yumoflatimagemanager.net.HttpRetry
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
internal data class ReleaseDto(
    val tag_name: String? = null,
    val name: String? = null,
    val body: String? = null,
    val published_at: String? = null,
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    val html_url: String? = null,
    val assets: List<ReleaseAssetDto>? = null
)

@JsonClass(generateAdapter = true)
internal data class ReleaseAssetDto(
    val name: String? = null,
    val browser_download_url: String? = null,
    val size: Long = 0L,
    val content_type: String? = null
)

/**
 * 把 GitHub 返回的原始字段归一成 ReleaseInfo；缺 tag 的条目直接丢弃（JSON 变形一律降级）。
 */
internal fun ReleaseDto.toReleaseInfo(): ReleaseInfo? {
    val tag = tag_name ?: return null
    val apk = assets.orEmpty().firstOrNull { (it.name ?: "").lowercase().endsWith(".apk") }
    return ReleaseInfo(
        version = normalizeVersion(tag),
        tag = tag,
        title = (name?.trim()?.takeIf { it.isNotEmpty() } ?: tag).take(120),
        notes = ReleaseNotes.toPlain(body),
        publishedAt = published_at.orEmpty(),
        prerelease = prerelease,
        htmlUrl = html_url.orEmpty(),
        apkUrl = apk?.browser_download_url,
        apkName = apk?.name,
        apkSizeBytes = apk?.size ?: 0L
    )
}

/**
 * GitHub Releases 客户端：匿名 GET，只带 Accept 与 User-Agent，不收集、不上报任何用户信息。
 * 超时故意压短（连接 8s / 读取 10s）：后台闲时检查宁可失败，也绝不拖住界面。
 */
class GithubReleasesApi(
    private val client: OkHttpClient = defaultClient(),
    private val repoPath: String = DEFAULT_REPO
) : ReleasesApi {

    private val moshi: Moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val listType = Types.newParameterizedType(List::class.java, ReleaseDto::class.java)
    private val listAdapter = moshi.adapter<List<ReleaseDto>>(listType)

    override suspend fun fetch(limit: Int, etag: String?): ReleasesResult = withContext(Dispatchers.IO) {
        val url = "https://api.github.com/repos/$repoPath/releases?per_page=" + limit.coerceIn(1, 30)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "YuMoBox-UpdateCheck")
            .apply { if (!etag.isNullOrBlank()) header("If-None-Match", etag) }
            .get()
            .build()
        var retryAfter: Long? = null
        HttpRetry.retrying(
            op = "检查更新",
            retryAfterOf = { retryAfter },
            failureOf = { r -> (r as? ReleasesResult.Err)?.let { HttpRetry.Failure(it.code, it.retryable) } }
        ) {
            retryAfter = null
            var response: Response? = null
            try {
                response = client.newCall(request).execute()
                when {
                    response.code == HttpCodeNotModified -> {
                        response.close(); response = null
                        ReleasesResult.Ok(emptyList(), notModified = true)
                    }
                    !response.isSuccessful -> {
                        val code = response.code
                        if (code == HttpCodeTooManyRequests) {
                            retryAfter = HttpRetry.retryAfterMillis(code, response.header("Retry-After"))
                        }
                        val detail = (runCatching { response.body?.string() }.getOrNull() ?: "").take(200)
                        ReleasesResult.Err(
                            code,
                            "HTTP $code${if (detail.isBlank()) "" else "：$detail"}",
                            HttpRetry.isRetryable(code) || code == HttpCodeForbidden
                        )
                    }
                    else -> {
                        val payload = response.body?.string() ?: ""
                        val dtos = runCatching { listAdapter.fromJson(payload) }.getOrNull()
                        if (dtos == null) {
                            ReleasesResult.Err(0, "更新信息格式无法解析，跳过本次", false)
                        } else {
                            ReleasesResult.Ok(dtos.mapNotNull { it.toReleaseInfo() })
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ReleasesResult.Err(0, "网络异常：${e.message}", true)
            } finally {
                response?.close()
            }
        }
    }

    companion object {
        const val DEFAULT_REPO = "YuMo-233/YuMoBox"
        const val HttpCodeNotModified = 304
        const val HttpCodeTooManyRequests = 429
        const val HttpCodeForbidden = 403

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}