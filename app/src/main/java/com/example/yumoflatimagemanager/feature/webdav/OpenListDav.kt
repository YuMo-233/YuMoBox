package com.example.yumoflatimagemanager.feature.webdav

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

internal const val LOCAL_DAV = "http://127.0.0.1:5244/dav/"

internal class DavFailure(message: String) : IOException(message)

internal data class DavEntry(val name: String, val folder: Boolean, val bytes: Long?) {
    val extension get() = name.substringAfterLast('.', "").lowercase()
    val video get() = extension in videos
    val media get() = video || extension in photos

    private companion object {
        val photos = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
        val videos = setOf("mp4", "3gp", "webm", "mkv", "m4v", "mov", "avi")
    }
}

internal class DavConnection(val address: String, val user: String, val password: String) {
    val root: HttpUrl = run {
        val url = address.trim().toHttpUrlOrNull() ?: throw DavFailure("请输入完整的 WebDAV 地址")
        if (!url.isHttps && url.host != "127.0.0.1") throw DavFailure("非本机服务必须使用 HTTPS")
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) {
            throw DavFailure("地址中不能包含账号、密码、查询参数或片段")
        }
        if (user.isBlank() || ':' in user || password.isEmpty()) throw DavFailure("请填写 WebDAV 用户名和密码")
        if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()
    }
}

private fun validName(name: String) = name.isNotBlank() && name != "." && name != ".." &&
    name.none { it == '/' || it == '\\' || it.isISOControl() }

/** 路径始终由当前目录和单个文件名组成，不直接访问服务端返回的 href。 */
internal class OpenListDav(private val connection: DavConnection) {
    @Volatile private var closed = false
    private val client = OkHttpClient.Builder()
        .addInterceptor { chain ->
            // 断开可能发生在文件暂存、检查重名或跟随下载跳转期间。
            if (closed) throw DavFailure("连接已断开")
            chain.proceed(chain.request())
        }
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).build()

    fun cancel() {
        closed = true
        client.dispatcher.cancelAll()
    }

    private fun target(path: List<String>, directory: Boolean): HttpUrl {
        val builder = connection.root.newBuilder()
        for (part in path) {
            if (!validName(part)) throw DavFailure("无效的文件名")
            builder.addPathSegment(part)
        }
        if (directory && path.isNotEmpty()) builder.addPathSegment("")
        return builder.build()
    }

    private fun request(url: HttpUrl) = Request.Builder().url(url)
        .header("Authorization", Credentials.basic(connection.user, connection.password, Charsets.UTF_8))

    private fun checkStatus(code: Int, upload: Boolean = false): Nothing = throw DavFailure(when (code) {
        401 -> "WebDAV 用户名或密码错误，请使用 OpenList 账号"
        403 -> if (upload) "上传被拒绝，请检查 WebDAV 管理权限和目标目录的写入权限"
            else "访问被拒绝，请检查 OpenList 账号状态和 WebDAV 读取权限"
        404, 405 -> "找不到目录或不支持 WebDAV，请检查挂载路径和 /dav/ 地址"
        409, 412 -> "目标文件已存在或目录不可写，未覆盖原文件"
        507 -> "云盘空间不足"
        else -> "WebDAV 请求失败（HTTP $code）"
    })

    fun list(path: List<String>): List<DavEntry> {
        val url = target(path, directory = true)
        val body = "<propfind xmlns=\"DAV:\"><prop><resourcetype/><getcontentlength/></prop></propfind>"
        val req = request(url).header("Depth", "1")
            .method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        return client.newCall(req).execute().use { response ->
            if (response.code != 207) checkStatus(response.code)
            parseListing(url, response)
        }
    }

    fun download(path: List<String>, destination: File, limit: Long = Long.MAX_VALUE) {
        var url = target(path, directory = false)
        try {
            for (hop in 0..5) {
                // 云盘可返回带时效的下载链接。后续跳转不携带 WebDAV 账号。
                val req = if (hop == 0) request(url) else Request.Builder().url(url)
                client.newCall(req.build()).execute().use { response ->
                    if (response.isRedirect) {
                        val next = response.header("Location")?.let(url::resolve)
                        if (next == null || !next.isHttps || next.username.isNotEmpty() || next.password.isNotEmpty()) {
                            throw DavFailure("下载跳转地址不安全")
                        }
                        url = next
                    } else {
                        if (response.code != 200) checkStatus(response.code)
                        val body = response.body ?: throw DavFailure("文件内容为空")
                        if (body.contentType()?.subtype == "html") throw DavFailure("返回了网页，请检查 WebDAV 地址")
                        if (body.contentLength() > limit) throw DavFailure("超过预览大小限制")
                        destination.outputStream().use { out ->
                            val stream = body.byteStream()
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var total = 0L
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                total += count
                                if (total > limit) throw DavFailure("超过预览大小限制")
                                out.write(buffer, 0, count)
                            }
                            if (total == 0L) throw DavFailure("文件内容为空")
                        }
                        return
                    }
                }
            }
            throw DavFailure("下载跳转次数过多")
        } catch (e: Exception) {
            destination.delete()
            throw e
        }
    }

    fun upload(folder: List<String>, name: String, source: File) {
        val url = target(folder + name, directory = false)
        // 部分服务不支持条件写入，额外列目录，避免无意覆盖已有备份。
        if (list(folder).any { it.name.equals(name, ignoreCase = true) }) checkStatus(412)
        val req = request(url).header("If-None-Match", "*")
            .put(source.asRequestBody("application/octet-stream".toMediaType())).build()
        client.newCall(req).execute().use { if (!it.isSuccessful) checkStatus(it.code, upload = true) }
    }
}

/** 只接受 Depth=1 的直接子项。忽略自身、其他站点、未成功返回的属性和重复项。 */
private fun parseListing(url: HttpUrl, response: Response): List<DavEntry> {
    val invalid = "目录格式不正确，请确认地址指向 WebDAV 服务"
    val body = response.body ?: throw DavFailure(invalid)
    val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(body.byteStream(), null)
    val result = linkedMapOf<String, DavEntry>()
    val parent = url.pathSegments.dropLast(1)
    var self = false
    var href = ""
    var folder = false
    var size: Long? = null
    var success = false
    var propFolder = false
    var propSize: Long? = null
    var propOk = false
    if (parser.nextTag() != XmlPullParser.START_TAG || parser.name != "multistatus") throw DavFailure(invalid)
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.namespace != "DAV:") continue
        if (parser.eventType == XmlPullParser.START_TAG) {
            when (parser.name) {
                "response" -> { href = ""; folder = false; size = null; success = false }
                "href" -> if (parser.depth == 3) href = parser.nextText().trim()
                "propstat" -> { propFolder = false; propSize = null; propOk = false }
                "collection" -> propFolder = true
                "getcontentlength" -> propSize = parser.nextText().trim().toLongOrNull()
                "status" -> if (parser.depth == 4) propOk = parser.nextText().contains(" 200")
            }
        } else if (parser.eventType == XmlPullParser.END_TAG) {
            if (parser.name == "propstat" && propOk) {
                success = true
                folder = folder || propFolder
                size = propSize ?: size
            }
            if (parser.name != "response" || !success || href.isBlank()) continue
            val child = url.resolve(href) ?: continue
            if (child.host != url.host || child.port != url.port || child.scheme != url.scheme) continue
            val parts = child.pathSegments.dropLastWhile { it.isEmpty() }
            if (parts == parent) { self = true; continue }
            if (parts.size != parent.size + 1 || parts.dropLast(1) != parent) continue
            val name = parts.last()
            if (validName(name)) result[name] = DavEntry(name, folder, size)
        }
    }
    if (!self && result.isEmpty()) throw DavFailure(invalid)
    return result.values.sortedWith(compareByDescending<DavEntry> { it.folder }.thenBy { it.name.lowercase() })
}
