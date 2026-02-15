package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType

/**
 * 相册排序配置管理组件
 */
@Composable
fun AlbumSortConfigManager(
    viewModel: MainViewModel,
    selectedAlbum: Album?
) {
    // 排序菜单状态
    var showSortMenu by remember { mutableStateOf(false) }

    // 显示排序菜单项
    DropdownMenuItem(
        text = { Text("排序") },
        onClick = { showSortMenu = true }
    )
    
    // 排序二级菜单
    DropdownMenu(
        expanded = showSortMenu,
        onDismissRequest = { showSortMenu = false },
        modifier = Modifier.width(200.dp)
    ) {
        // 我的相册排序选项
        Text(
            text = "我的相册",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            fontWeight = FontWeight.Bold
        )
        
        // 我的相册排序类型选项
        AlbumListSortOption(
            sortType = SortType.NAME,
            label = "按名称排序",
            isMainAlbums = false,
            viewModel = viewModel
        )
        
        AlbumListSortOption(
            sortType = SortType.MODIFY_TIME,
            label = "按修改时间排序",
            isMainAlbums = false,
            viewModel = viewModel
        )
        
        AlbumListSortOption(
            sortType = SortType.IMAGE_COUNT,
            label = "按图片数量排序",
            isMainAlbums = false,
            viewModel = viewModel
        )
        
        androidx.compose.material3.HorizontalDivider()
        
        // 主要相册排序选项
        Text(
            text = "主要相册",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            fontWeight = FontWeight.Bold
        )
        
        // 主要相册排序类型选项
        AlbumListSortOption(
            sortType = SortType.NAME,
            label = "按名称排序",
            isMainAlbums = true,
            viewModel = viewModel
        )
        
        AlbumListSortOption(
            sortType = SortType.MODIFY_TIME,
            label = "按修改时间排序",
            isMainAlbums = true,
            viewModel = viewModel
        )
        
        AlbumListSortOption(
            sortType = SortType.IMAGE_COUNT,
            label = "按图片数量排序",
            isMainAlbums = true,
            viewModel = viewModel
        )
    }
}

/**
 * 相册列表排序选项组件
 */
@Composable
private fun AlbumListSortOption(
    sortType: SortType,
    label: String,
    isMainAlbums: Boolean,
    viewModel: MainViewModel
) {
    val currentSortConfig: SortConfig = if (isMainAlbums) {
        ConfigManager.readAlbumConfig().mainAlbumsSortConfig
    } else {
        ConfigManager.readAlbumConfig().albumsSortConfig
    }
    
    DropdownMenuItem(
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(label)
                if (currentSortConfig.type == sortType) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = "当前排序",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        },
        onClick = {
            val newSortConfig = SortConfig(sortType, currentSortConfig.direction)
            if (isMainAlbums) {
                viewModel.updateMainAlbumsSortConfig(newSortConfig)
            } else {
                viewModel.updateAlbumsSortConfig(newSortConfig)
            }
        }
    )
}

/**
 * 排序类型选项组件
 */
@Composable
private fun SortTypeOption(
    sortType: SortType,
    label: String,
    currentSortConfig: SortConfig?,
    onSelect: () -> Unit
) {
    DropdownMenuItem(
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(label)
                if (currentSortConfig?.type == sortType) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = "当前排序",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        },
        onClick = onSelect
    )
}