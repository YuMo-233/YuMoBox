package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.sync.media.MediaCloudActions

/**
 * 云媒体状态角标（阶段二）：把"这张图/这个相册在本地↔云端关系里的状态"画成一个小圆角标。
 *
 * 口径来自 `docs/cloud-media-icon-standard.md`（对齐 OneDrive Files On-Demand 的三态 + 传输态）：
 * - [CLOUD_ONLY] 仅联机 → 蓝色云朵轮廓
 * - [LOCAL_AVAILABLE] 本地可用（本地有 + 云端有）→ 绿色勾
 * - [PINNED] 始终保留（固定到本机）→ 绿色实心圆 + 白勾
 * - [SYNCING] 正在同步 → 云 + 同步箭头
 * - [ERROR] 同步错误 → 红圈 + 白叉
 * - [MIXED] 文件夹混合态（部分本地部分云端）→ 蓝云 + 角标
 *
 * 判定逻辑抽成纯函数（[badgeForImage] / [badgeForAlbum]），便于单测；绘制抽成 [CloudStatusBadge]。
 *
 * **图片级只用到其中三态**（[CLOUD_ONLY] / [SYNCING] / [ERROR]，见 [badgeForImage]）；
 * [LOCAL_AVAILABLE] / [PINNED] / [MIXED] 现**仅相册级**（[badgeForAlbum]）使用。
 */
enum class MediaCloudBadge {
    CLOUD_ONLY,
    LOCAL_AVAILABLE,
    PINNED,
    SYNCING,
    ERROR,
    MIXED
}

/**
 * 单张图的角标判定（纯函数）。
 *
 * 规则（2026-11-12 统一，用户口径）：**本地有文件的图一律不画角标**。
 * "本地+云"是本项目的常态（接入即上传、下载即落地），常态不该长期挂标；此前只有
 * "经本 App 下载过"的图（落点表有记录）画勾，"本地上传上去"的图不画，同一状态两种表现
 * ——用户反馈"不统一"。现统一为：只标"本机没有、需要下载"的纯云图。
 *
 * - 传输态（下载中/失败）仍临时显示：下载完即变本地，角标随之消失。
 * - [CLOUD_ONLY] 纯云（本机无文件，未下载）→ 蓝云。
 */
fun badgeForImage(
    image: ImageItem,
    syncing: Boolean = false,
    failed: Boolean = false
): MediaCloudBadge? {
    if (failed) return MediaCloudBadge.ERROR
    if (syncing) return MediaCloudBadge.SYNCING
    // 纯云图（本机无文件）→ 显示"仅联机"，提示这张需要下载。
    if (image.isCloudOnly) return MediaCloudBadge.CLOUD_ONLY
    // 本地有文件（下载来的、上传上去的、固定到本机的）→ 一律不画。
    return null
}

/**
 * 该图此刻是否属于"正在下载的目标"——决定是否给它画"同步中"角标（纯函数）。
 *
 * **不能**只判"有下载在跑 && 这是纯云图"：那样同页**所有**未下载云图都会一起变"下载中"，
 * 而用户只下了选中的几张（真机反馈 bug）。必须再限定"这张是本次下载目标"。
 *
 * @param targetRemoteIds 本次下载目标的 remoteId 集合（调用方由选中项算出）
 */
fun isSyncingTarget(
    image: ImageItem,
    downloadInProgress: Boolean,
    targetRemoteIds: Set<String>
): Boolean = downloadInProgress && image.remoteId != null && image.remoteId in targetRemoteIds

/**
 * 相册卡片的角标判定（纯函数）。
 * @param localCount 相册内本地文件数
 * @param cloudCount 相册内云图（未下载）数
 * @param isLinked 是否已接入云端（**不能只看 cloudDriveId**：本地相册接入后该字段仍为空，
 *                 且全部已下载的相册云图列表为空，故由调用方用 `isCloudLinked` 判定后传入）
 */
fun badgeForAlbum(
    album: Album,
    localCount: Int,
    cloudCount: Int,
    cloudStateOfAlbum: String? = null,
    isLinked: Boolean = album.cloudDriveId != null
): MediaCloudBadge? {
    // 纯云相册（云端有、本机无同名本地目录）
    if (album.type == AlbumType.CLOUD) return MediaCloudBadge.CLOUD_ONLY
    // 本地相册：未接入云端 → 不画
    if (!isLinked) return null
    // 已接入：按子项聚合（官方无文件夹态定义，本项目自定，见标准文档 §2）
    if (cloudStateOfAlbum == MediaCloudActions.STATE_PINNED) return MediaCloudBadge.PINNED
    return when {
        localCount > 0 && cloudCount > 0 -> MediaCloudBadge.MIXED
        localCount == 0 && cloudCount > 0 -> MediaCloudBadge.CLOUD_ONLY
        else -> MediaCloudBadge.LOCAL_AVAILABLE
    }
}

/**
 * 云朵填充色：近白（用户指定"白云朵"）——描边提供对比，故内部用白。
 *
 * **硬编码色豁免（品牌/功能色）**：必须是固定的近白，才能与任意主题背景形成对比；
 * 若改主题色，「白云朵」的 OneDrive 图示语义就丢了。
 */
private val CloudFillColor = Color(0xFFFAFAFA)

/**
 * 仅联机（纯云，未下载）的描边色：**固定蓝**（OneDrive 风格，不随主题）。
 *
 * **硬编码色豁免（品牌/功能色）**：对齐 OneDrive Files On-Demand 的「仅联机」蓝，
 * 主题化会与其他云状态（主题色描边）混淆。
 */
private val CloudOnlyStrokeColor = Color(0xFF2B7CD3)

/**
 * 云朵描边内缩量：**功能常数，不是间距**。
 * 外层云图标满尺寸、内层白色云缩进此值 → 露出的那一圈就是"描边"。
 * 改它等于改描边粗细，与 Spacing 档位无关。
 */
private val CloudStrokeInset = 1.2.dp

/**
 * 角标颜色映射（纯函数）：把「角标状态 → 颜色」从 Composable 里抽出来，便于单测逐条钉死。
 *
 * - 仅联机 / 混合 / 同步中 → 固定蓝 [CloudOnlyStrokeColor]
 * - 错误 → [scheme].error（红）
 * - 其余（本地可用 / 已固定）→ [scheme].primary（主题色）
 *
 * 抽出前后渲染结果完全一致：Composable 里原 `when (badge)` 的唯一职责就是这个映射。
 */
fun badgeTintColor(badge: MediaCloudBadge, scheme: ColorScheme): Color = when (badge) {
    MediaCloudBadge.CLOUD_ONLY, MediaCloudBadge.MIXED, MediaCloudBadge.SYNCING -> CloudOnlyStrokeColor
    MediaCloudBadge.ERROR -> scheme.error
    else -> scheme.primary
}

/**
 * 云状态角标（形如 OneDrive）：**不画外圈圆**，云朵直接撑满角标；云有描边、内部留白（白云）。
 *
 * 三态（用户口径）：
 * - **仅联机**   = 蓝描边 + 白云，**无**右下标记
 * - **本地可用**（已下载）= 主题色描边 + 白云 + 右下**对钩**
 * - **已固定**   = 主题色描边 + 白云 + 右下**图钉**
 *
 * 实现：双层云叠加出"描边+填充"（外层描边色、内层略小的白色）；右下标记是独立小图标，
 * **叠在云朵外侧**（不压云轮廓）。云形左重右轻，见 [CustomIcons.CloudFill]。
 */
@Composable
fun CloudStatusBadge(
    badge: MediaCloudBadge,
    modifier: Modifier = Modifier,
    sizeDp: Int = 18
) {
    val theme = MaterialTheme.colorScheme
    // 描边色：仅联机=固定蓝；其余=主题色；错误=红（映射见 [badgeTintColor]）
    val strokeColor = badgeTintColor(badge, theme)
    val isError = badge == MediaCloudBadge.ERROR
    // 右下标记：本地可用→对钩；已固定→图钉；仅联机→无
    val markerIcon = when (badge) {
        MediaCloudBadge.LOCAL_AVAILABLE -> Icons.Filled.Check
        MediaCloudBadge.PINNED -> Icons.Filled.PushPin
        else -> null
    }

    Box(modifier = modifier.size(sizeDp.dp)) {
        if (isError) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "云状态:$badge",
                tint = strokeColor, // 错误态下 strokeColor 即 scheme.error
                modifier = Modifier.align(Alignment.Center).size((sizeDp - 2).dp)
            )
        } else {
            // 云朵：描边层（满尺寸）+ 填充层（内缩 1.dp）→ 露边 = 细描边
            Icon(
                imageVector = if (badge == MediaCloudBadge.SYNCING) Icons.Filled.CloudSync
                else CustomIcons.CloudFill,
                contentDescription = "云状态:$badge",
                tint = strokeColor,
                modifier = Modifier.matchParentSize()
            )
            Icon(
                imageVector = if (badge == MediaCloudBadge.SYNCING) Icons.Filled.CloudSync
                else CustomIcons.CloudFill,
                contentDescription = null,
                tint = CloudFillColor,
                modifier = Modifier.matchParentSize().padding(CloudStrokeInset)
            )
            // 右下小标记：对钩 / 图钉（在云外右下角，带描边底板使其在任意背景可辨）
            if (markerIcon != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size((sizeDp * 0.58f).dp)
                        .background(color = strokeColor, shape = CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = markerIcon,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size((sizeDp * 0.40f).dp)
                    )
                }
            }
        }
    }
}
