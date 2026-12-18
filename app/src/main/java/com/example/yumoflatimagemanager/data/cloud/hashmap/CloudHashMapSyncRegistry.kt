package com.example.yumoflatimagemanager.data.cloud.hashmap

import android.content.Context
import com.example.yumoflatimagemanager.sync.media.CloudDriveClients
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 每账号一份 CloudHashMapSync 的进程内注册表（Item 404 阶段 2d）。
 * 只做对象缓存与依赖装配，不在 forAccount 内发起任何网络请求。
 */
object CloudHashMapSyncRegistry {
    private val syncs = ConcurrentHashMap<String, CloudHashMapSync>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun forAccount(context: Context, accountId: String): CloudHashMapSync? {
        val acct = accountId.trim()
        if (acct.isEmpty()) return null
        return syncs.computeIfAbsent(acct) {
            val client = CloudDriveClients.forAccount(acct, context)
            val store = CloudHashMapStore(acct, File(context.filesDir, "cloud_hash_map"))
            CloudHashMapSync(store = store, client = client, scope = scope)
        }
    }

    fun clearForTest() {
        syncs.clear()
    }
}
