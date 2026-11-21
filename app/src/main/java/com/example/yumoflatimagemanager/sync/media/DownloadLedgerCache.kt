package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 下载账本"本地已存在"校验的 **mtime 门控缓存**。
 *
 * 背景（真机实测，vivo S15）：账本 215 条逐条 `File.exists()` ≈ 300ms；按目录批量
 * `list()` 同样 ≈360ms——公共存储走 FUSE，单次内核往返 ~1.4ms 且并发无法缩短，
 * 两者都是"syscall 数 × 单次延迟"。而 POSIX 语义下**目录 mtime 只在增/删/改名时变化**，
 * 所以"目录里有哪些文件"这个问题的答案在上次列举后、mtime 未变期间是恒定的。
 *
 * 因此：磁盘缓存 `目录 → (mtime, 文件名集合)`；每次启动对每个涉及目录只做一次
 * `lastModified()`（1 次 stat/目录），未变 → 直接用缓存名单；变了 → 重新 `list()` 并写回。
 * 文件被删/新增必然改目录 mtime → 缓存自动失效，不存在"账本说文件在其实没了"的陈旧风险，
 * 与逐条 exists 的判定结果等价（名字在目录列举里 = 文件存在）。
 *
 * 缓存文件放 cacheDir（`ledger_dir_cache.json`）：可随时删除重建，崩溃/清缓存都安全。
 */
object DownloadLedgerCache {

    private const val CACHE_FILE = "ledger_dir_cache.json"

    /**
     * 等价于对每个账本条目做 `exists(pathKeyOf(loc))`，但把 syscall 数从"条数"
     * 压到"目录数（mtime）+ 变化目录数（readdir）"。
     *
     * @param locations 账本：remoteId → file:// 落点
     * @param pathOf    落点 → 磁盘绝对路径（无法归一返回 null，走逐条 exists）
     */
    suspend fun liveDownloadedRemoteIdsCached(
        context: Context,
        locations: Map<String, String>,
        pathOf: (String) -> String?
    ): Set<String> {
        if (locations.isEmpty()) return emptySet()
        return coroutineScope {
            // 1) 读缓存 + 按目录分组（两个便宜步骤，主调用线程做即可，避免再开协程的开销）
            val tRead = android.os.SystemClock.uptimeMillis()
            val cache = readCache(context)
            val tGroup = android.os.SystemClock.uptimeMillis()
            // pathOf（content:// → 磁盘路径）实测 215 条 ~450ms：resolveFilePath 走 MediaStore，
            // 与 exists 同级慢。账本 remoteId → loc 是稳定的，把"URI→路径"解析结果也持久化，
            // 只有账本新增条目才重新解析；空串 = 解析过但失败。
            val cachedPaths = cachePaths(context)
            val newPaths = HashMap<String, String>()
            val byDir = HashMap<String, MutableList<Pair<String, String>>>() // 目录 → (remoteId, 文件名)
            val fallback = ArrayList<Pair<String, String?>>()                  // (remoteId, 绝对路径)
            for ((remoteId, loc) in locations) {
                val cachedPath = cachedPaths[remoteId]
                val p = if (cachedPath != null && locations[remoteId] == loc) {
                    cachedPath.ifEmpty { null }
                } else {
                    val resolved = pathOf(loc)
                    newPaths[remoteId] = resolved.orEmpty()
                    resolved
                }
                if (p == null || !p.startsWith("/")) {
                    fallback.add(remoteId to p)
                    continue
                }
                val f = File(p)
                val dir = f.parent
                if (dir == null) {
                    fallback.add(remoteId to p)
                    continue
                }
                byDir.getOrPut(dir) { ArrayList() }.add(remoteId to f.name)
            }
            val tGrouped = android.os.SystemClock.uptimeMillis()

            // 2) 每目录并行：mtime 未变用缓存，变了重新 list（FUSE 串行化，但目录数少，
            //    总耗时 = 8×1.4ms + 变化目录×45ms，冷启动场景通常全部命中缓存）
            val newCacheEntries = HashMap<String, Pair<Long, Set<String>>>()
            var statOnlyMs = 0L
            var listedMs = 0L
            var listedCount = 0
            val live = byDir.keys.map { dir ->
                async(Dispatchers.IO) {
                    val dirFile = File(dir)
                    val t0 = android.os.SystemClock.uptimeMillis()
                    val mtime = dirFile.lastModified()
                    statOnlyMs += android.os.SystemClock.uptimeMillis() - t0
                    val cached = cache[dir]
                    val names: Set<String> = if (cached != null && cached.first == mtime) {
                        cached.second
                    } else {
                        listedMs += android.os.SystemClock.uptimeMillis() - t0
                        listedCount++
                        val listed = runCatching {
                            dirFile.list()?.toHashSet()
                        }.getOrNull() ?: emptySet()
                        // list 返回 null = 目录不存在（下载后整目录被清）：记空集，mtime=0 也会
                        // 与下次真实 mtime 不等而自然重验。
                        newCacheEntries[dir] = (mtime to listed)
                        listed
                    }
                    names
                }
            }.awaitAll()
            val union = HashSet<String>()
            for (n in live) union.addAll(n)

            if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                    "ev=ledger_cache readCache=${tGroup - tRead} pathOf=${tGrouped - tGroup}" +
                        " resolvedN=${newPaths.size}/${locations.size}" +
                        " dirs=${byDir.size} stat=${statOnlyMs} listed=$listedCount listedMs=$listedMs" +
                        " hit=${byDir.size - listedCount}/${byDir.size}"
                )
            }
            // 3) 缓存里已记录的目录也要刷新进 newCacheEntries，写回时保留未变目录
            for ((dir, entry) in cache) {
                if (dir in byDir && entry.first == File(dir).lastModified()) {
                    newCacheEntries[dir] = entry
                }
            }

            // 4) 归一失败的条目回退逐条 exists（量应≈0）
            val fb = coroutineScope {
                fallback.map { (remoteId, p) ->
                    async(Dispatchers.IO) { remoteId.takeIf { p != null && File(p).exists() } }
                }.awaitAll().filterNotNull()
            }

            // 5) 异步写回（不阻塞返回；失败仅影响下次命中）。新增的路径解析一并落盘。
            if (newCacheEntries.isNotEmpty() || newPaths.isNotEmpty()) {
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching { writeCache(context, newCacheEntries) }
                    runCatching { writePaths(context, cachedPaths + newPaths) }
                }
            }
            union.union(fb).toCollection(HashSet(locations.size))
        }
    }

    private const val PATHS_FILE = "ledger_path_cache.json"

    /**
     * remoteId → 磁盘路径（空串 = 解析过但失败）。key 是 remoteId，value 有效性以
     * "loc 未变"为条件（调用方比对 `locations[remoteId] == loc`）。
     */
    private fun cachePaths(context: Context): Map<String, String> {
        val f = File(context.cacheDir, PATHS_FILE)
        if (!f.exists()) return emptyMap()
        return runCatching {
            val root = JSONObject(f.bufferedReader().use { it.readText() })
            val out = HashMap<String, String>()
            for (key in root.keys()) out[key] = root.getString(key)
            out
        }.getOrDefault(emptyMap())
    }

    private fun writePaths(context: Context, paths: Map<String, String>) {
        val root = JSONObject()
        for ((k, v) in paths) root.put(k, v)
        val tmp = File(context.cacheDir, "$PATHS_FILE.tmp")
        tmp.writeText(root.toString())
        val dst = File(context.cacheDir, PATHS_FILE)
        if (!tmp.renameTo(dst)) {
            dst.writeText(root.toString())
            tmp.delete()
        }
    }

    /** @return 目录 → (mtime, 文件名集合) */
    private fun readCache(context: Context): Map<String, Pair<Long, Set<String>>> {
        val f = File(context.cacheDir, CACHE_FILE)
        if (!f.exists()) return emptyMap()
        return runCatching {
            val root = JSONObject(f.bufferedReader().use { it.readText() })
            val out = HashMap<String, Pair<Long, Set<String>>>()
            for (key in root.keys()) {
                val e = root.getJSONObject(key)
                val names = HashSet<String>()
                val arr = e.optJSONArray("names") ?: JSONArray()
                for (i in 0 until arr.length()) names.add(arr.getString(i))
                out[key] = (e.getLong("mtime") to names)
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun writeCache(context: Context, entries: Map<String, Pair<Long, Set<String>>>) {
        val dir = context.cacheDir
        val root = JSONObject()
        for ((d, entry) in entries) {
            val e = JSONObject()
            e.put("mtime", entry.first)
            e.put("names", JSONArray(entry.second.toList()))
            root.put(d, e)
        }
        val tmp = File(dir, "$CACHE_FILE.tmp")
        tmp.writeText(root.toString())
        val dst = File(dir, CACHE_FILE)
        if (!tmp.renameTo(dst)) {
            dst.writeText(root.toString())
            tmp.delete()
        }
    }
}
