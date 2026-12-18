package com.example.yumoflatimagemanager.data.cloud.dedup

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Item 406 阶段 A：`duplicate_groups` 的落库（ADR 0057「去重组」+ D10 口径）。
 *
 * 只做 `replaceAll`：在一个事务里先清旧行、再写新行（幂等），**不删任何其他表数据**；
 * 不自动删、不自动合并（D10：一律只提示不自动处理）。
 *
 * 表列现状（本阶段**不改 schema**）与判定输出的差距（已上报协调人，阶段 B 需要时再走迁移加列）：
 * - `member_landing_ids`：列名按 ADR 0057 是「落点 id 列表」，但判定层只拿到 `accountId`+`albumId`
 *   （没有 landingId），故存成员 JSON 数组；
 * - `status`：ADR 0057 定义 `SUGGESTED/CONFIRMED/DISMISSED`（用户处置三态），
 *   而本层写的是判定置信度 `CONFIRMED/HINT/SUSPECT`（表上无 CHECK 约束，可原样落库）；
 * - `key`：存建议的稳定分组键（图片级 = `pixel-sha256-v1 + hash + sizeBytes`，相册级 = 两册标识）；
 * - `hitRate` / `scope` 没有列，不落库（阶段 B 展示时按 confidence + members 推）。
 */
object DuplicateGroupsStore {

    private const val TABLE = "duplicate_groups"

    /**
     * 用 `suggestions` 全量替换 `duplicate_groups`（事务内先删后写，幂等）。
     * 返回写入的行数；**不触碰任何其他表**。
     *
     * `dbName` 仅供单测隔离库文件，生产调用不传。
     */
    @JvmStatic
    fun replaceAll(
        context: Context,
        suggestions: List<DuplicateSuggestion>,
        now: Long,
        dbName: String? = null
    ): Int {
        val store = if (dbName == null) CloudStore(context) else CloudStore(context, dbName)
        try {
            val db = store.writableDatabase
            db.beginTransaction()
            try {
                db.delete(TABLE, null, null)
                var written = 0
                for (suggestion in suggestions) {
                    val values = ContentValues().apply {
                        put("id", suggestion.id)
                        put("key", suggestion.key)
                        put("member_landing_ids", encodeMembers(suggestion.members))
                        put("status", suggestion.confidence.wire)
                        put("created_at", now)
                    }
                    db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
                    written++
                }
                db.setTransactionSuccessful()
                return written
            } finally {
                db.endTransaction()
            }
        } finally {
            store.close()
        }
    }

    /**
     * 解析 `member_landing_ids` 里存的成员 JSON（阶段 B / 单测用；
     * 与 [replaceAll] 的写法对称，输入非法时返回空列表而不是抛）。
     */
    fun decodeMembers(stored: String?): List<DuplicateMember> {
        if (stored.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(stored) }.getOrNull() ?: return emptyList()
        val members = ArrayList<DuplicateMember>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            members += DuplicateMember(
                accountId = obj.optString("accountId"),
                albumId = obj.optString("albumId"),
                albumName = obj.optString("albumName"),
                remoteId = obj.optString("remoteId"),
                name = obj.optString("name"),
                sizeBytes = obj.optLong("sizeBytes")
            )
        }
        return members
    }

    private fun encodeMembers(members: List<DuplicateMember>): String {
        val array = JSONArray()
        // 与判定层一致：成员按 (accountId, albumId, remoteId, name) 排序，保证落库字节稳定。
        for (member in members.sortedWith(compareBy(
            { it.accountId },
            { it.albumId },
            { it.remoteId },
            { it.name }
        ))) {
            val obj = JSONObject()
            obj.put("accountId", member.accountId)
            obj.put("albumId", member.albumId)
            obj.put("albumName", member.albumName)
            obj.put("remoteId", member.remoteId)
            obj.put("name", member.name)
            obj.put("sizeBytes", member.sizeBytes)
            array.put(obj)
        }
        return array.toString()
    }
}
