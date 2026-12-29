package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 主页相册卡上的云盘角标数据（ADR 0057 阶段 3）。
 *
 * 把原来的单一蓝角标（[MediaCloudBadge]）扩展成「服务商 + 账号」；
 * 去重确认的重复副本再叠一个云标并挂「两份副本」标签。
 */
data class CloudAlbumBadge(
    val providerLabel: String,
    val accountLabel: String,
    val duplicateCopies: Boolean = false,
    /** 该相册命中的去重确认重复组数量（0 = 不显示重复角标）。 */
    val duplicateCount: Int = 0,
)

/**
 * 云盘角标（左下）：云标 + 「服务商 · 账号」；重复副本画双云标 + 「两份副本」。
 *
 * 配色沿用阶段二的硬编码蓝（与 [CloudStatusBadge] 一致，非 token 豁免见该文件注释），
 * 保证深浅主题下都读得清。
 */
@Composable
fun CloudAlbumAccountBadge(badge: CloudAlbumBadge, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .background(Color(0xCC0B57D0), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Cloud,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(12.dp),
        )
        if (badge.duplicateCopies) {
            Icon(
                imageVector = Icons.Filled.Cloud,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(12.dp),
            )
        }
        Text(
            text = badge.providerLabel + " · " + badge.accountLabel,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (badge.duplicateCount > 0 || badge.duplicateCopies) {
            Text(
                text = if (badge.duplicateCount > 0) badge.duplicateCount.toString() + " 组重复" else "两份副本",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}
