package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.compose.collectAsLazyPagingItems
import com.example.yumoflatimagemanager.ui.components.EmptyState
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.paging.MediaPagingSource
import com.example.yumoflatimagemanager.ui.components.DragScrollThumb
import com.example.yumoflatimagemanager.ui.components.SimplifiedImageCard
import com.example.yumoflatimagemanager.ui.components.badgeForImage
import kotlinx.coroutines.launch

@Composable
fun AllMediaScreen(viewModel: MainViewModel, onImageClick: (ImageItem) -> Unit) {
	val pager = Pager(PagingConfig(pageSize = 60, prefetchDistance = 30)) {
		MediaPagingSource { page, pageSize ->
			// 演示：从现有内存列表分页（后续替换为MediaStore真分页）
			val all = viewModel.filteredImages
			val from = ((page - 1) * pageSize).coerceAtLeast(0)
			val to = (from + pageSize).coerceAtMost(all.size)
			if (from >= to) emptyList() else all.subList(from, to)
		}
	}
	// 云角标：本地有文件的图不画；纯云图显示蓝云（本页无多选下载，不显示"同步中"）。
	val lazyItems = pager.flow.collectAsLazyPagingItems()
	val listState = rememberLazyListState()
	val scope = rememberCoroutineScope()
	val density = LocalDensity.current

	// 分页源总长 = 内存列表长度（当前演示分页即其切片），单列一行一图。
	// 行距必须用“真实行高”：卡片 fillMaxWidth+forceSquare → 卡高 = 屏宽 − LazyColumn 左右各 8dp 的 contentPadding；
	// 再叠加纵向 spacedBy(8.dp) 间距。旧实现误用“屏宽/4（≈列宽）”当行高，行号换算整体错位。
	val totalItems = viewModel.filteredImages.size
	val rowHeightPx = with(density) {
		(LocalConfiguration.current.screenWidthDp.toFloat().dp - 16.dp).toPx() + 8.dp.toPx()
	}

	Box(modifier = Modifier.fillMaxSize()) {
		// 空态：没有任何媒体时不留白屏
		if (totalItems == 0) {
			EmptyState(
				icon = androidx.compose.material.icons.Icons.Filled.Image,
				title = "还没有照片",
				message = "添加或拍摄一些照片后，它们会显示在这里"
			)
		}
		LazyColumn(
			state = listState,
			modifier = Modifier.fillMaxSize(),
			contentPadding = PaddingValues(8.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp)
		) {
			items(lazyItems.itemCount) {
				val image = lazyItems[it]
				if (image != null) {
					SimplifiedImageCard(
						image = image,
						cloudBadge = badgeForImage(image),
						onImageClick = onImageClick,
						onImageLongClick = { },
						isSelected = false,
						isSelectionMode = false,
						columnCount = 4 // 默认4列
					)
				}
			}
		}

		// 拖拽快滚胶囊：所有媒体为单列分页，按行=item 映射
		if (totalItems > 1) {
			DragScrollThumb(
				scrollOffsetPxProvider = {
					listState.firstVisibleItemScrollOffset.toFloat() +
						listState.firstVisibleItemIndex * rowHeightPx
				},
				totalRows = totalItems,
				scrollByPx = { delta ->
				scope.launch { listState.scrollBy(delta) }
			},
			modifier = Modifier.fillMaxSize(),
			// LazyColumn 的 contentPadding：顶部 8dp 决定胶囊起始对齐，底部 8dp 是可继续滚动的真实行程
			topInsetDp = 8.dp,
			bottomContentPadDp = 8.dp,
			rowHeightPx = rowHeightPx,
			// 用户设置「滚动条常驻」：打开后胶囊不淡出，随时可拖
			persistent = viewModel.persistentScrollThumb
			)
		}
	}
}
