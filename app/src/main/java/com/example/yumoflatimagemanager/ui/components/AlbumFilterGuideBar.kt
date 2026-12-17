package com.example.yumoflatimagemanager.ui.components

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter

/**
 * 系统级「减少动效」开关：设置里把动画时长倍率调到 0（开发者选项/无障碍）即算开启。
 * 读一次即记住：这类系统设置不该在每次重组时都跨进程查。
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f) == 0f
    }
}

/**
 * 「仅本地 / 仅云端」筛选态下的底部引导条（Item 354）。
 *
 * 目的：用户误触筛选行后相册「凭空变少」，这条贴底提示说明现在是什么模式、藏了几个，
 * 并给一个「显示全部」主按钮一键退出。回调里由页面负责：滚回筛选行 → 闪光 → 清筛选。
 *
 * 可见性由 [AlbumFilterGuide.isVisible] 决定（态 != ALL）：未筛选时整条不渲染、不留占位。
 * 位置由调用方 align 到贴底 + 安全区内；网格额外让出 [AlbumFilterGuideBarHeightDp] 的底部
 * padding，保证最后一格不被盖住。
 *
 * 语义色用主强调（信息/状态提示），不用错误红——被筛掉不是错误。
 */
@Composable
fun AlbumFilterGuideBar(
    state: CustomAlbumFilter,
    hiddenCount: Int,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier,
    reduceMotion: Boolean = rememberReduceMotion(),
) {
    val visible = AlbumFilterGuide.isVisible(state)
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        // 减少动效：直接切显隐，不做位移与淡入淡出（D5 回退）。
        enter = if (reduceMotion) {
            EnterTransition.None
        } else {
            fadeIn(tween(AlbumFilterGuide.ANIM_MILLIS)) +
                slideInVertically(tween(AlbumFilterGuide.ANIM_MILLIS)) { height -> height / 2 }
        },
        exit = if (reduceMotion) {
            ExitTransition.None
        } else {
            fadeOut(tween(AlbumFilterGuide.ANIM_MILLIS)) +
                slideOutVertically(tween(AlbumFilterGuide.ANIM_MILLIS)) { height -> height / 2 }
        },
    ) {
        val message = AlbumFilterGuide.message(state, hiddenCount)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(AlbumFilterGuideBarHeightDp.dp)
                .semantics(mergeDescendants = true) { stateDescription = message },
            shape = RoundedCornerShape(AlbumFilterGuideBarCornerRadiusDp.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.FilterAlt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onShowAll,
                    modifier = Modifier.height(36.dp),
                    contentPadding = PaddingValues(
                        horizontal = 10.dp,
                        vertical = 0.dp,
                    ),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Text(
                        text = AlbumFilterGuide.SHOW_ALL_LABEL,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
