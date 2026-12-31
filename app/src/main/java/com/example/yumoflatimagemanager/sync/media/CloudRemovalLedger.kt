package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import android.net.Uri
import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/** 设备独有的操作记录。先同步落盘再作废旧任务，未证实的远端结果不能清账。 */
object CloudRemovalLedger {
    private val prefs get() = AppApplication.appContext.getSharedPreferences("cloud_member_removals", Context.MODE_PRIVATE)
    private const val DONE = "deleted"
    private const val RELEASE = "released"
    private const val PENDING = "delete:"
    private const val DETACH = "detach:"

    internal data class Pending(
        val account: String, val drive: String, val remote: String, val version: String, val requiresLocal: Boolean
    )

    /** 只枚举已确认的精确版本。取消接入需要再次核对全册，不能按单张自动补删。 */
    internal fun pending(): List<Pending> = prefs.all.mapNotNull { (path, value) ->
        if (value !is String || (!value.startsWith(PENDING) && !value.startsWith(DETACH))) return@mapNotNull null
        val parts = path.split('/')
        if (parts.size != 3) return@mapNotNull null
        Pending(Uri.decode(parts[0]), Uri.decode(parts[1]), Uri.decode(parts[2]),
            value.substringAfter(':'), value.startsWith(DETACH))
    }

    internal fun pendingVersion(account: String, drive: String, remote: String): String? =
        state(account, drive, remote)?.takeIf { it.startsWith(PENDING) || it.startsWith(DETACH) }
            ?.substringAfter(':')

    // 账号行本身已绑定服务商。各段编码后拼接，任意一段都可以含分隔符。
    private fun key(accountId: String?, driveId: String, remoteId: String) =
        "${Uri.encode(accountId.orEmpty())}/${Uri.encode(driveId)}/${Uri.encode(remoteId)}"

    private fun state(accountId: String?, driveId: String, remoteId: String) =
        prefs.getString(key(accountId, driveId, remoteId), null)

    fun wasDeleted(accountId: String?, driveId: String, remoteId: String): Boolean =
        accountId != null && state(accountId, driveId, remoteId) == DONE

    fun isDeleting(accountId: String?, driveId: String, remoteId: String): Boolean {
        if (accountId == null) return false
        val value = state(accountId, driveId, remoteId)
        return value == DONE || value?.startsWith(PENDING) == true || value?.startsWith(DETACH) == true ||
            CloudAlbumBindings.isDetached(accountId, driveId)
    }

    fun blocksDownload(accountId: String?, driveId: String, remoteId: String): Boolean =
        isDeleting(accountId, driveId, remoteId) ||
            (accountId != null && state(accountId, driveId, remoteId) == RELEASE)

    fun blocksUpload(accountId: String?, driveId: String, file: File): Boolean {
        if (accountId == null) return false
        if (CloudAlbumBindings.isDetached(accountId, driveId)) return true
        val local = fileIdentity(file) ?: return true
        return wasLocalDeleteRequested(accountId, driveId, local)
    }

    internal fun wasLocalDeleteRequested(accountId: String, driveId: String, identity: String): Boolean =
        prefs.contains("local/" + key(accountId, driveId, identity))

    // Windows 的 JVM 测试卷不提供 fileKey。正式环境缺少身份时一律保留文件。
    @androidx.annotation.VisibleForTesting
    internal var testFileKey: ((File) -> String?)? = null

    /** 文件位置可变，后写入的同名新文件不继承删除意图。 */
    internal fun fileIdentity(file: File): String? = runCatching {
        val attr = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!attr.isRegularFile) return null
        val identity = attr.fileKey() ?: testFileKey?.invoke(file) ?: return null
        "$identity:${attr.size()}:${attr.lastModifiedTime()}"
    }.getOrNull()

    @Synchronized
    internal fun requestDelete(
        accountId: String, driveId: String, versions: Map<String, String>, localIdentities: Set<String> = emptySet(),
        requiresLocal: Boolean = false
    ): Boolean {
        if (accountId.isBlank() || driveId.isBlank()) return false
        val edit = prefs.edit()
        for ((id, version) in versions) {
            if (id.isBlank() || version.isBlank() || version.trim() == "*") return false
            val old = state(accountId, driveId, id)
            if (old == DONE) continue
            val previous = pendingVersion(accountId, driveId, id)
            if (previous != null && previous != version) return false
            // 任何时候都不能把取消接入的剩余工作降级成无需本机副本的自动删除。
            val prefix = if (requiresLocal || old?.startsWith(DETACH) == true) DETACH else PENDING
            edit.putString(key(accountId, driveId, id), prefix + version)
        }
        for (identity in localIdentities) {
            edit.putBoolean("local/" + key(accountId, driveId, identity), true)
        }
        return edit.commit()
    }

    @Synchronized
    internal fun confirmDeleted(accountId: String, driveId: String, remoteId: String, version: String): Boolean {
        if (pendingVersion(accountId, driveId, remoteId) != version) return false
        return prefs.edit().putString(key(accountId, driveId, remoteId), DONE).commit()
    }

    @Synchronized
    internal fun release(accountId: String, driveId: String, remoteId: String): Boolean {
        if (isDeleting(accountId, driveId, remoteId)) return false
        return prefs.edit().putString(key(accountId, driveId, remoteId), RELEASE).commit()
    }

    @Synchronized
    fun clearRelease(accountId: String?, driveId: String, remoteId: String): Boolean {
        if (accountId == null || state(accountId, driveId, remoteId) != RELEASE) return true
        return prefs.edit().remove(key(accountId, driveId, remoteId)).commit()
    }
}
