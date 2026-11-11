package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.utils.PinyinUtils

/**
 * 添加标签引用对话框
 */
@Composable
fun AddTagReferenceDialog(
    available: List<TagEntity>,
    onDismiss: () -> Unit,
    onSelect: (TagEntity) -> Unit,
    viewModel: MainViewModel? = null
) {
    // 搜索状态
    var searchQuery by remember { mutableStateOf("") }
    val keyboardController = LocalSoftwareKeyboardController.current
    
    // 过滤后的标签列表（带拼音搜索 + 相似度排序）
    val filteredTags = remember(available, searchQuery) {
        if (searchQuery.isBlank()) {
            available
        } else {
            available.mapNotNull { tag ->
                val result = PinyinUtils.matchMultiTerm(listOf(tag.name), searchQuery)
                if (result.matched) tag to result.score else null
            }.sortedByDescending { it.second }.map { it.first }
        }
    }
    
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Card(
            modifier = Modifier
                .requiredWidth(350.dp)
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text(
                    text = "选择要引用的标签",
                    fontSize = MaterialTheme.typography.titleLarge.fontSize,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(12.dp))
                
                // 搜索栏和创建按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("搜索标签...") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "搜索"
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Clear,
                                        contentDescription = "清除搜索"
                                    )
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { keyboardController?.hide() }
                        )
                    )
                    
                    // 创建标签按钮
                    Button(
                        onClick = {
                            if (searchQuery.isNotBlank()) {
                                val name = searchQuery.trim()
                                viewModel?.let { vm ->
                                    val parentTagId = vm.tagViewModel.selectedTagForReference ?: return@Button
                                    vm.tagViewModel.createTagAndReferenceImmediate(
                                        parentTagId = parentTagId,
                                        tagName = name,
                                        onDismiss = onDismiss
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .size(40.dp),
                        contentPadding = PaddingValues()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = "创建标签"
                        )
                    }
                }
                
                Spacer(modifier = Modifier.height(12.dp))
                
                if (filteredTags.isEmpty()) {
                    Text(
                        text = if (searchQuery.isNotEmpty()) "未找到匹配的标签" else "暂无可引用的标签", 
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(filteredTags) { t ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(t) }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tag,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(text = t.name)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
                // 取消按钮
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("取消")
                }
            }
        }
    }
}

