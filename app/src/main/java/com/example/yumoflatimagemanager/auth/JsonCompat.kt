package com.example.yumoflatimagemanager.auth

import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * WebView 里跑同步 JS 的桥：evaluateJavascript 是异步回调，这里用 latch 收敛成同步返回，
 * 供 [AliyunWebScan.extractCredential] 取 localStorage。
 */
class SyncJavascriptBridge(private val webView: WebView) {

    fun evaluateJavascriptSync(script: String): String? {
        val latch = CountDownLatch(1)
        val ref = AtomicReference<String?>(null)
        runCatching {
            webView.post {
                webView.evaluateJavascript(script) { value ->
                    ref.set(value)
                    latch.countDown()
                }
            }
        }
        return if (latch.await(3, TimeUnit.SECONDS)) ref.get() else null
    }
}

/** 去掉 JSON 字符串字面量的外层引号与基本转义（evaluateJavascript 返回值形态）。 */
fun unquoteJsonStringLiteral(raw: String): String? {
    if (raw.length < 2 || !raw.startsWith('"') || !raw.endsWith('"')) return null
    return raw.substring(1, raw.length - 1)
}

/** 解析一段 JSON 对象为 Map（容错返回 null）。 */
fun parseJsonMap(raw: String): Map<String, Any>? = runCatching {
    val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    val type = Types.newParameterizedType(MutableMap::class.java, String::class.java, Any::class.java)
    moshi.adapter<Map<String, Any>>(type).fromJson(raw)
}.getOrNull()
