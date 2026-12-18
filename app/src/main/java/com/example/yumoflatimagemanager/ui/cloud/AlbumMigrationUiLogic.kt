package com.example.yumoflatimagemanager.ui.cloud

import com.example.yumoflatimagemanager.data.cloud.CloudAccountStatus
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.migration.MigrationState

/**
 * 整本相册迁移界面纯逻辑（Item 407 阶段 B）。
 *
 * 目标账号筛选、风险提示、状态文案、可重试判定全部是纯函数，不依赖 Compose / Android，
 * 便于 JVM 单测直接断言（也供 mutation 测试定点变异）。
 */
const val ALBUM_MIGRATION_NO_TARGET = "没有可选的同服务商其他账号"
const val ALBUM_MIGRATION_CROSS_PROVIDER_NOTE = "跨服务商迁移暂不支持（二期）"
const val ALBUM_MIGRATION_CONFIRM_NOTE = "将复制到目标账号并校验，校验与切换成功后才会删除源账号副本"
const val ALBUM_MIGRATION_ALIYUN_WARNING = "阿里云盘空间大，但会对图片做内容检测，私密相册/隐私照片可能被检测封号，隐私照片建议留在微软 OneDrive。"

/** 目标账号候选：仅同服务商、非源账号、状态可用（ACTIVE）；跨服务商一期不支持。 */
fun eligibleTargets(
    sourceAccountId: String,
    sourceProvider: CloudProvider,
    accounts: List<CloudAccountUi>
): List<CloudAccountUi> =
    accounts.filter { it.provider == sourceProvider && it.id != sourceAccountId && it.status == CloudAccountStatus.ACTIVE }

/** 目标账号风险提示：阿里云盘提示内容检测/封号风险；OneDrive 无提示。 */
fun riskWarning(targetProvider: CloudProvider): String? = when (targetProvider) {
    CloudProvider.ALIYUN -> ALBUM_MIGRATION_ALIYUN_WARNING
    CloudProvider.ONEDRIVE -> null
}

/** 迁移状态中文标签（覆盖状态机全部 6 态）。 */
fun stateLabel(state: MigrationState): String = when (state) {
    MigrationState.COPYING -> "复制中"
    MigrationState.VERIFYING -> "校验中"
    MigrationState.SWITCHING -> "切换归属中"
    MigrationState.CLEANING -> "清理源文件"
    MigrationState.DONE -> "已完成"
    MigrationState.FAILED -> "迁移失败"
}

/** 只有 FAILED 可重试（engine.recover）；其余状态不可重试。 */
fun canRecover(state: MigrationState): Boolean = state == MigrationState.FAILED

/** 云盘中心「整本相册迁移」列表行：一本有云端 PRIMARY 落点的相册。 */
data class MigratableAlbumUi(
    val albumName: String,
    val sourceAccountId: String,
    val sourceAccountLabel: String,
    val sourceProvider: CloudProvider,
    val imageCount: Int
)

/** 迁移运行态（进度弹窗读它）。 */
data class AlbumMigrationUiState(
    val albumName: String,
    val sourceAccountId: String,
    val sourceAccountLabel: String,
    val targetAccountId: String,
    val targetAccountLabel: String,
    val state: MigrationState,
    val copiedCount: Int = 0,
    val totalCount: Int = 0,
    val error: String? = null,
    val migrationId: String? = null,
    val running: Boolean = false
)
