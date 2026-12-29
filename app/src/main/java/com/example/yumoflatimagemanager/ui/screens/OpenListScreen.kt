package com.example.yumoflatimagemanager.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.yumoflatimagemanager.feature.webdav.*
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID

private const val MOBILE_RELEASES = "https://github.com/OpenListTeam/OpenList-Mobile/releases/latest"
private const val GUIDE = "https://doc.oplist.org/guide/drivers/aliyundrive_open"

private fun Context.openCompanion(url: String? = null) {
    val intent = if (url == null) packageManager.getLaunchIntentForPackage("com.openlist.mobile")
        else Intent(Intent.ACTION_VIEW, Uri.parse(url))
    if (intent == null || runCatching { startActivity(intent) }.isFailure) {
        AppMessageBus.show(if (url == null) "请先安装 OpenList Mobile" else "无法打开链接", kind = AppMessageBus.NoticeKind.ERROR)
    }
}

@Composable
private fun ConnectionForm(saved: DavConnection?, busy: Boolean, forget: () -> Unit,
                           connect: (String, String, String, Boolean) -> Unit) {
    val context = LocalContext.current
    var address by remember(saved) { mutableStateOf(saved?.root?.toString() ?: LOCAL_DAV) }
    var user by remember(saved) { mutableStateOf(saved?.user.orEmpty()) }
    var password by remember(saved) { mutableStateOf(saved?.password.orEmpty()) }
    var rememberLogin by remember(saved) { mutableStateOf(saved != null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("通过 OpenList 访问阿里云盘", style = MaterialTheme.typography.titleMedium)
        Text("在同一部手机上启动 OpenList Mobile，或使用已有的 HTTPS 服务。在 OpenList 里先挂载阿里云盘，按官方页面提示完成授权。", style = MaterialTheme.typography.bodyMedium)
        Row {
            OutlinedButton(onClick = { context.openCompanion() }) { Text("打开 OpenList") }
            TextButton(onClick = { context.openCompanion(MOBILE_RELEASES) }) { Text("安装页") }
            TextButton(onClick = { context.openCompanion(GUIDE) }) { Text("挂载指南") }
        }
        Text("使用单独的 OpenList 账号。浏览需 WebDAV 读取权限，备份还需 WebDAV 管理权限和目标目录的写入权限。请勿填写阿里云盘密码或验证码。", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(address, { address = it; password = "" }, enabled = !busy, singleLine = true,
            label = { Text("WebDAV 地址") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().testTag("dav_address"))
        OutlinedTextField(user, { user = it; password = "" }, enabled = !busy, singleLine = true,
            label = { Text("OpenList 用户名") }, modifier = Modifier.fillMaxWidth().testTag("dav_user"))
        OutlinedTextField(password, { password = it }, enabled = !busy, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            label = { Text("WebDAV 密码") }, modifier = Modifier.fillMaxWidth().testTag("dav_password"))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(rememberLogin, { rememberLogin = it }, enabled = !busy)
            Text("在本机加密记住连接")
        }
        Button(onClick = { connect(address, user, password, rememberLogin) },
            enabled = !busy && address.isNotBlank() && user.isNotBlank() && password.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().testTag("dav_connect")) { Text(if (busy) "正在连接…" else "连接并浏览") }
        if (saved != null) TextButton(onClick = forget, enabled = !busy) { Text("忘记已保存的连接") }
    }
}

private fun Exception.userMessage() = when (this) {
    is DavFailure -> message.orEmpty()
    is SocketTimeoutException -> "连接超时，请确认服务正在运行"
    is javax.net.ssl.SSLException -> "无法验证服务器的 HTTPS 证书"
    is IOException -> "读写失败，请检查 OpenList 服务、网络和可用空间"
    else -> "操作失败，请确认服务地址、文件格式和权限"
}

private suspend fun Context.uploadMedia(client: OpenListDav, folder: List<String>, uri: Uri) {
    val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: throw DavFailure("无法读取所选文件名")
    if (!DavEntry(name, false, null).media) throw DavFailure("请选择支持的图片或视频")
    // 文档提供方可能无法预报长度，先暂存单个文件，避免将大视频读进内存。
    val source = File.createTempFile("dav-upload", ".tmp", cacheDir)
    try {
        val stream = contentResolver.openInputStream(uri) ?: throw DavFailure("无法打开所选文件")
        stream.use { input ->
            source.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        client.upload(folder, name, source)
    } finally {
        source.delete()
    }
}

@Composable
internal fun OpenListScreen(onExit: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = remember { DavStore(context) }
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<DavConnection?>(null) }
    var connecting by remember { mutableStateOf<OpenListDav?>(null) }
    var client by remember { mutableStateOf<OpenListDav?>(null) }
    var folder by remember { mutableStateOf(emptyList<String>()) }
    var items by remember { mutableStateOf(emptyList<DavEntry>()) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val busy = loading || operation != null
    var opToken by remember { mutableStateOf("") }
    val mediaDir = remember { File(context.cacheDir, "dav-${UUID.randomUUID()}") }

    LaunchedEffect(Unit) {
        try {
            saved = withContext(Dispatchers.IO) { store.read() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            error = "无法读取上次的连接，请重新输入"
        } finally { loading = false }
    }
    DisposableEffect(Unit) {
        onDispose {
            connecting?.cancel()
            client?.cancel()
            if (AppMessageBus.notice.value?.opToken == opToken) AppMessageBus.dismiss()
            // 大图页在本页面之上，退出本页才清除本次浏览缓存。
            kotlin.concurrent.thread { mediaDir.deleteRecursively() }
        }
    }

    fun runTask(label: String, task: suspend () -> String) {
        if (operation != null) return
        error = null
        opToken = UUID.randomUUID().toString()
        AppMessageBus.showIndeterminate(label, opToken)
        operation = scope.launch {
            try {
                val message = task()
                AppMessageBus.show(message, opToken = opToken)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.userMessage()
                AppMessageBus.show(e.userMessage(), kind = AppMessageBus.NoticeKind.ERROR)
            } finally {
                connecting = null
                operation = null
            }
        }
    }

    fun refresh(dav: OpenListDav, path: List<String>) = runTask("正在读取目录") {
        val entries = withContext(Dispatchers.IO) { dav.list(path) }
        folder = path
        items = entries
        "目录已更新"
    }

    fun disconnect() {
        client?.cancel()
        client = null
        items = emptyList()
        folder = emptyList()
        pending = emptyList()
        error = null
    }

    fun back() {
        val dav = client
        when {
            busy -> onExit()
            dav == null -> onExit()
            folder.isEmpty() -> disconnect()
            else -> refresh(dav, folder.dropLast(1))
        }
    }
    BackHandler { back() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        pending = uris.distinct()
    }
    Surface(modifier = modifier.fillMaxSize()) {
        Column {
            SettingsTopBar("OpenList · WebDAV", onBack = { back() })
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error) }
            val dav = client
            if (dav == null && !loading) {
                ConnectionForm(saved, busy, forget = {
                    runTask("正在移除连接") {
                        withContext(Dispatchers.IO) { store.clear() }
                        saved = null
                        "已移除本机连接"
                    }
                }) { address, user, password, persist ->
                    runTask("正在连接 OpenList") {
                        val config = DavConnection(address, user, password)
                        val candidate = OpenListDav(config)
                        connecting = candidate
                        val entries = withContext(Dispatchers.IO) {
                            val result = candidate.list(emptyList())
                            ensureActive()
                            if (persist) store.save(config) else if (saved != null) store.clear()
                            result
                        }
                        saved = config.takeIf { persist }
                        items = entries
                        client = candidate
                        "已连接 OpenList"
                    }
                }
            } else if (dav != null) {
                DavFolder(dav, folder, items, busy, mediaDir,
                    refresh = { refresh(dav, folder) }, disconnect = { disconnect() },
                    choose = { picker.launch(arrayOf("image/*", "video/*")) },
                    open = { item ->
                        if (item.folder) refresh(dav, folder + item.name)
                        else runTask(if (item.video) "正在下载完整视频，下载后播放" else "正在下载原图") {
                            val local = withContext(Dispatchers.IO) {
                                mediaDir.mkdirs()
                                mediaDir.listFiles()?.filter { it.name.startsWith("view") }?.forEach { it.delete() }
                                val file = File.createTempFile("view", ".${item.extension}", mediaDir)
                                dav.download(folder + item.name, file)
                                file
                            }
                            val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
                                .filterIsInstance<Activity>().firstOrNull() ?: throw DavFailure("无法打开查看器")
                            PhotoViewerActivity.start(activity, listOf(Uri.fromFile(local)), 0)
                            "下载完成"
                        }
                    })
                if (pending.isNotEmpty()) {
                    AlertDialog(onDismissRequest = { pending = emptyList() },
                        title = { Text("备份到当前文件夹？") },
                        text = { Text("将上传 ${pending.size} 个原文件到 /${folder.joinToString("/")}。同名文件会跳过。") },
                        confirmButton = { TextButton(onClick = {
                            val chosen = pending
                            pending = emptyList()
                            runTask("正在备份") {
                                var done = 0
                                var lastError: String? = null
                                for ((index, uri) in chosen.withIndex()) {
                                    AppMessageBus.showProgress("正在备份 ${index + 1}/${chosen.size}", index.toFloat() / chosen.size, opToken = opToken)
                                    try {
                                        withContext(Dispatchers.IO) { context.uploadMedia(dav, folder, uri) }
                                        done++
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        lastError = e.userMessage()
                                    }
                                }
                                try {
                                    items = withContext(Dispatchers.IO) { dav.list(folder) }
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    throw DavFailure("已备份 $done/${chosen.size}，目录刷新失败，请稍后刷新")
                                }
                                if (lastError != null) throw DavFailure("已备份 $done/${chosen.size}，$lastError")
                                "已备份 $done 个文件"
                            }
                        }) { Text("备份") } },
                        dismissButton = { TextButton(onClick = { pending = emptyList() }) { Text("取消") } })
                }
            }
        }
    }
}

@Composable
private fun DavFolder(
    dav: OpenListDav, folder: List<String>, entries: List<DavEntry>, busy: Boolean, mediaDir: File,
    refresh: () -> Unit, disconnect: () -> Unit, choose: () -> Unit, open: (DavEntry) -> Unit,
) {
    val visible = remember(entries) { entries.filter { it.folder || it.media } }
    var previews by remember { mutableStateOf(false) }
    val permits = remember { Semaphore(2) }
    Text("/" + folder.joinToString("/"), Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = refresh, enabled = !busy) { Text("刷新") }
        TextButton(onClick = disconnect, enabled = !busy) { Text("断开") }
        Spacer(Modifier.weight(1f))
        Button(onClick = choose, enabled = !busy, modifier = Modifier.testTag("dav_backup")) { Text("备份到这里") }
    }
    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = previews, onCheckedChange = { previews = it })
        Text("预览小图（会下载 4 MB 内的照片）", Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.bodySmall)
    }
    if (visible.isEmpty()) Text("此处没有文件夹、照片或视频", Modifier.padding(16.dp))
    key(folder, entries) {
        LazyVerticalGrid(columns = GridCells.Adaptive(108.dp), contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(visible, key = { it.name }) { item ->
                Column(Modifier.clickable(enabled = !busy) { open(item) }) {
                    Surface(Modifier.fillMaxWidth().aspectRatio(1f), shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceVariant) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(when { item.folder -> "文件夹"; item.video -> "▶ 视频"; else -> item.extension.uppercase() },
                                style = MaterialTheme.typography.labelLarge)
                            if (previews && !item.folder && !item.video && (item.bytes ?: 0L) in 1L..4_194_304L) {
                                var photo by remember { mutableStateOf<File?>(null) }
                                LaunchedEffect(item) {
                                    permits.withPermit {
                                        try {
                                            photo = withContext(Dispatchers.IO) {
                                                mediaDir.mkdirs()
                                                File.createTempFile("preview", ".${item.extension}", mediaDir).also {
                                                    dav.download(folder + item.name, it, limit = 4_194_304L)
                                                }
                                            }
                                        } catch (_: IOException) { /* 保留格式标签，点击可重新加载。 */ }
                                    }
                                }
                                DisposableEffect(Unit) { onDispose { photo?.delete() } }
                                photo?.let { AsyncImage(model = it, contentDescription = null, modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop) }
                            }
                        }
                    }
                    Text(item.name, Modifier.padding(top = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
