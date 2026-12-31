package com.example.yumoflatimagemanager.sync.media

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.yumoflatimagemanager.AppApplication
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** 不把文件名、路径、大小或空版本当作云端版本。账号行已包含服务商。 */
fun CloudDriveItem.versionKey(): String = eTag?.takeIf { it.isNotBlank() && it != "*" }
    ?: contentHash?.takeIf { !it.isBlank() && hashAlgorithm != null && hashAlgorithm != CloudContentHashAlgorithm.UNKNOWN }
        ?.let { "${hashAlgorithm!!.wire}:$it" }.orEmpty()

/** 每次传输只记录这一份文件的证据。改名保留文件身份，不需要重算整册。 */
object CloudReplicaVersions {
    private class Store(context: Context) : SQLiteOpenHelper(context, "cloud_replica_versions.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE replica (account TEXT, drive TEXT, remote TEXT, version TEXT, " +
                "identity TEXT NOT NULL, digest TEXT NOT NULL, PRIMARY KEY(account, drive, remote))")
            db.execSQL("CREATE INDEX replica_local ON replica(account, drive, identity)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private val store by lazy { Store(AppApplication.appContext) }

    internal fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return Base64.getEncoder().encodeToString(hash.digest())
    }

    internal fun record(
        accountId: String, driveId: String, remoteId: String, version: String, file: File, digest: String
    ): Boolean {
        if (accountId.isBlank() || driveId.isBlank() || remoteId.isBlank() || digest.isBlank()) return false
        val identity = CloudRemovalLedger.fileIdentity(file) ?: return false
        val values = ContentValues().apply {
            put("account", accountId)
            put("drive", driveId)
            put("remote", remoteId)
            put("version", version)
            put("identity", identity)
            put("digest", digest)
        }
        return runCatching { store.writableDatabase.replaceOrThrow("replica", null, values) != -1L }.getOrDefault(false)
    }

    /** 批处理先一次读取本册映射。身份重复时两张都不认领，不重读文件内容。 */
    internal fun forAlbum(account: String, drive: String): Map<String, String> = runCatching {
        val ids = mutableMapOf<String, String>()
        store.readableDatabase.rawQuery(
            "SELECT identity, MIN(remote) FROM replica WHERE account=? AND drive=? GROUP BY identity HAVING COUNT(*)=1",
            arrayOf(account, drive)
        ).use { cursor -> while (cursor.moveToNext()) ids[cursor.getString(0)] = cursor.getString(1) }
        ids
    }.getOrElse { emptyMap() }

    fun remoteIdFor(accountId: String, driveId: String, file: File): String? {
        val identity = CloudRemovalLedger.fileIdentity(file) ?: return null
        return runCatching {
            store.readableDatabase.rawQuery(
                "SELECT remote FROM replica WHERE account=? AND drive=? AND identity=? LIMIT 2",
                arrayOf(accountId, driveId, identity)
            ).use { cursor -> if (cursor.count == 1 && cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
    }

    /** 供短锁内二次核对。初次授权必须先在锁外调用 [matches] 比对内容。 */
    fun sameFile(accountId: String, driveId: String, remoteId: String, file: File): Boolean =
        remoteId.isNotBlank() && remoteIdFor(accountId, driveId, file) == remoteId

    fun matches(accountId: String, driveId: String, remoteId: String, eTag: String, file: File): Boolean {
        if (eTag.isBlank() || eTag == "*" || remoteId.isBlank()) return false
        val identity = CloudRemovalLedger.fileIdentity(file) ?: return false
        return runCatching {
            val recorded = store.readableDatabase.rawQuery(
                "SELECT digest FROM replica WHERE account=? AND drive=? AND remote=? AND version=? AND identity=?",
                arrayOf(accountId, driveId, remoteId, eTag, identity)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            recorded != null && recorded == digest(file) && identity == CloudRemovalLedger.fileIdentity(file)
        }.getOrDefault(false)
    }
}
