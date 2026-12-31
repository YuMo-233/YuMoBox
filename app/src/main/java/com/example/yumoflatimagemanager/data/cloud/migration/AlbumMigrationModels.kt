package com.example.yumoflatimagemanager.data.cloud.migration

import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import org.json.JSONArray
import org.json.JSONObject

/**
 * 整本相册迁移的状态机（ADR 0057「迁移状态机」一期：同服务商跨账号）。
 *
 * 顺序是硬约束：COPYING → VERIFYING → SWITCHING → CLEANING → DONE。
 * **切主成功才删源（D11）**：删源只发生在 CLEANING，而 CLEANING 只能由 SWITCHING 成功后进入；
 * VERIFYING 不通过或 SWITCHING 失败时任务停在 FAILED，源云端文件一个都不动。
 */
enum class MigrationState {
    COPYING,
    VERIFYING,
    SWITCHING,
    CLEANING,
    DONE,
    FAILED;

    companion object {
        fun parse(raw: String?): MigrationState? {
            val text = raw?.trim()?.uppercase().orEmpty()
            if (text.isEmpty()) return null
            return entries.firstOrNull { it.name == text }
        }
    }
}

/** 一条迁移任务（对应 `album_migrations` 行，phase 列存 [state]）。 */
data class AlbumMigration(
    val id: String,
    val sourceAccountId: String,
    val targetAccountId: String,
    val provider: CloudProvider,
    val albumName: String,
    val state: MigrationState,
    val totalCount: Int = 0,
    val copiedCount: Int = 0,
    val verifiedCount: Int = 0,
    val error: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0
)

/** 迁移清单保存源、目标的文件身份、版本和上传回执。 */
data class MigrationItem(
    val name: String,
    val sizeBytes: Long,
    val sourceRemoteId: String,
    val targetRemoteId: String? = null,
    // 旧版会把同名同大小推断为已上传。无回执的旧记录绝不能据此切主、清源。
    val uploadAcknowledged: Boolean = false,
    val sourceVersion: String? = null,
    val targetVersion: String? = null
)

/**
 * 任务的附加锚点。
 *
 * 为什么不加列：`album_migrations` 现有列只有 album_id / source_landing_id / target_account_id /
 * phase / total / copied / verified / manifest_json / error / retry_count / created_at / updated_at，
 * 一期不改 schema（ADR 0057 D14），所以「源账号、目标落点、源目录 id、失败时停在哪一步、逐图清单」
 * 全部塞进 manifest_json（payload），由 [MigrationManifestCodec] 编解码。
 */
data class MigrationManifest(
    val albumId: String = "",
    val provider: CloudProvider = CloudProvider.ONEDRIVE,
    val sourceAccountId: String = "",
    val sourceLandingId: String = "",
    val sourceRemoteDirId: String = "",
    val targetLandingId: String? = null,
    val targetRemoteDirId: String? = null,
    /** 失败时停在哪个阶段；FAILED 行靠它续跑（不重走已完成步骤）。 */
    val failedState: MigrationState? = null,
    val items: List<MigrationItem> = emptyList()
)

/** 迁移任务 + 它的 payload（store 的读写单位）。 */
data class AlbumMigrationRecord(
    val migration: AlbumMigration,
    val manifest: MigrationManifest
)

/** 请求校验结果：一期只放行同服务商、不同账号。 */
sealed class MigrationValidation {
    data class Ok(val provider: CloudProvider) : MigrationValidation()
    data class Rejected(val reason: String) : MigrationValidation()
}

/**
 * 迁移请求校验（ADR 0057 D2/D7）：源/目标账号都必须是已接入账号、provider 必须相同、账号必须不同。
 * 跨服务商（OneDrive → 阿里云盘）一期直接拒绝，留二期；同账号没有迁移意义。
 */
fun validateMigrationAccounts(
    sourceAccountId: String?,
    targetAccountId: String?,
    providerOf: (String) -> CloudProvider?
): MigrationValidation {
    val source = sourceAccountId?.trim().orEmpty()
    val target = targetAccountId?.trim().orEmpty()
    if (source.isEmpty() || target.isEmpty()) {
        return MigrationValidation.Rejected("源账号或目标账号为空，无法迁移")
    }
    if (source == target) {
        return MigrationValidation.Rejected("目标账号与源账号相同，无需迁移")
    }
    val sourceProvider = providerOf(source)
        ?: return MigrationValidation.Rejected("源账号未接入云盘：$source")
    val targetProvider = providerOf(target)
        ?: return MigrationValidation.Rejected("目标账号未接入云盘：$target")
    if (sourceProvider != targetProvider) {
        return MigrationValidation.Rejected(
            "一期只支持同服务商跨账号迁移（${sourceProvider.wire} → ${targetProvider.wire} 暂不支持）"
        )
    }
    return MigrationValidation.Ok(sourceProvider)
}

/** manifest_json 的编解码（payload 列，不加 schema）。 */
object MigrationManifestCodec {

    data class Decoded(val albumName: String, val manifest: MigrationManifest)

    fun encode(manifest: MigrationManifest, albumName: String): String {
        val json = JSONObject()
        json.put("albumId", manifest.albumId)
        json.put("albumName", albumName)
        json.put("provider", manifest.provider.wire)
        json.put("sourceAccountId", manifest.sourceAccountId)
        json.put("sourceLandingId", manifest.sourceLandingId)
        json.put("sourceRemoteDirId", manifest.sourceRemoteDirId)
        json.put("targetLandingId", manifest.targetLandingId ?: JSONObject.NULL)
        json.put("targetRemoteDirId", manifest.targetRemoteDirId ?: JSONObject.NULL)
        json.put("failedState", manifest.failedState?.name ?: JSONObject.NULL)
        val items = JSONArray()
        for (item in manifest.items) {
            items.put(
                JSONObject()
                    .put("name", item.name)
                    .put("sizeBytes", item.sizeBytes)
                    .put("sourceRemoteId", item.sourceRemoteId)
                    .put("targetRemoteId", item.targetRemoteId ?: JSONObject.NULL)
                    .put("uploadAcknowledged", item.uploadAcknowledged)
                    .put("sourceVersion", item.sourceVersion ?: JSONObject.NULL)
                    .put("targetVersion", item.targetVersion ?: JSONObject.NULL)
            )
        }
        json.put("items", items)
        return json.toString()
    }

    fun decode(raw: String?): Decoded? {
        if (raw.isNullOrBlank()) return null
        return try {
            val json = JSONObject(raw)
            val items = mutableListOf<MigrationItem>()
            val array = json.optJSONArray("items") ?: JSONArray()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                items.add(
                    MigrationItem(
                        name = item.optString("name"),
                        sizeBytes = item.optLong("sizeBytes"),
                        sourceRemoteId = item.optString("sourceRemoteId"),
                        targetRemoteId = item.optStringOrNull("targetRemoteId"),
                        uploadAcknowledged = item.optBoolean("uploadAcknowledged", false),
                        sourceVersion = item.optStringOrNull("sourceVersion"),
                        targetVersion = item.optStringOrNull("targetVersion")
                    )
                )
            }
            Decoded(
                albumName = json.optString("albumName"),
                manifest = MigrationManifest(
                    albumId = json.optString("albumId"),
                    provider = CloudProvider.parse(json.optString("provider")) ?: CloudProvider.ONEDRIVE,
                    sourceAccountId = json.optString("sourceAccountId"),
                    sourceLandingId = json.optString("sourceLandingId"),
                    sourceRemoteDirId = json.optString("sourceRemoteDirId"),
                    targetLandingId = json.optStringOrNull("targetLandingId"),
                    targetRemoteDirId = json.optStringOrNull("targetRemoteDirId"),
                    failedState = MigrationState.parse(json.optStringOrNull("failedState")),
                    items = items
                )
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() }
    }
}
