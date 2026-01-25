package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.BuildConfig

/**
 * 关于页面
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    BackHandler {
        viewModel.navigateToAlbums()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        TopAppBar(
            title = { Text(text = "关于") },
            navigationIcon = {
                IconButton(onClick = { viewModel.navigateToAlbums() }) {
                    Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "返回")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onSurface
            )
        )

        Spacer(modifier = Modifier.height(16.dp))

        Text(text = "YuMoBox", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "作者与项目",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(6.dp))
        val uriHandler = LocalUriHandler.current
        Text(
            text = "个人主页： https://space.bilibili.com/330802155",
            modifier = Modifier.clickable { uriHandler.openUri("https://space.bilibili.com/330802155") },
            style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "源码仓库： https://github.com/YuMo-233/YuMoBox",
            modifier = Modifier.clickable { uriHandler.openUri("https://github.com/YuMo-233/YuMoBox") },
            style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)
        )

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "简介",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = "YuMoBox 是一款轻量的本地图片管理应用，专注于隐私相册管理和本地相册浏览体验。")

        Spacer(modifier = Modifier.height(12.dp))

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "正式声明",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = "• 本软件由作者个人开发和维护，所有权利归作者所有，详细许可信息请参见仓库中的 LICENSE 文件。")
        Spacer(modifier = Modifier.height(6.dp))
        val uriHandler2 = LocalUriHandler.current
        Text(
            text = "Bilibili： https://space.bilibili.com/330802155",
            modifier = Modifier.clickable { uriHandler2.openUri("https://space.bilibili.com/330802155") },
            style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)
        )
        Text(
            text = "代码托管： https://github.com/YuMo-233/YuMoBox",
            modifier = Modifier.clickable { uriHandler2.openUri("https://github.com/YuMo-233/YuMoBox") },
            style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)
        )
        Text(text = "• 免责声明：本软件按“现状（AS IS）”提供，作者不对因使用本软件而产生的任何直接或间接损失承担责任。")

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "隐私与数据",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = "• 本应用不上传您的媒体文件到任何服务器，所有媒体数据仅保存在本地设备（除非您手动导出或同步至第三方服务）。")
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = "• 为提供部分功能，应用可能会请求本地存储权限；所请求权限仅用于访问与管理本地媒体文件。")

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "法律与合规",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = "• 本软件不提供任何法律或专业咨询。若您在使用中涉及法律问题，请咨询合格的法律专业人士。")
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = "• 若本软件的任何部分与当地法律冲突，以当地法律为准。")

        Spacer(modifier = Modifier.height(16.dp))

        Text(text = "鸣谢", style = MaterialTheme.typography.titleMedium)
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = "感谢开源社区中提供的库与灵感，以及所有使用并反馈的用户。")

        Spacer(modifier = Modifier.height(24.dp))

        Text(text = "最后更新：${BuildConfig.BUILD_TIME}", style = MaterialTheme.typography.bodySmall)
    }
}
