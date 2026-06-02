package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.*
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.media.AlbumPathHelper

@Composable
fun CreateAlbumDialog(
    onCreate: (String) -> Unit,
    onCancel: () -> Unit,
    customAlbums: List<Album> = emptyList()
) {
    var albumName by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun validateAndCreate(): Boolean {
        val trimmed = albumName.trim()
        if (trimmed.isEmpty()) {
            errorMessage = "请输入文件夹名称"
            return false
        }
        if (!AlbumPathHelper.isValidAlbumName(trimmed)) {
            errorMessage = "名称包含无效字符（/ \\ * ? \" < > | :）或以.开头"
            return false
        }
        if (customAlbums.any { it.name.equals(trimmed, ignoreCase = true) }) {
            errorMessage = "已存在同名相册"
            return false
        }
        errorMessage = null
        onCreate(trimmed)
        return true
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("创建新文件夹") },
        text = {
            Column {
                TextField(
                    value = albumName,
                    onValueChange = {
                        albumName = it
                        errorMessage = null
                    },
                    placeholder = { Text("请输入文件夹名称") },
                    modifier = Modifier.fillMaxWidth(),
                    isError = errorMessage != null,
                    supportingText = {
                        errorMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = {
                        validateAndCreate()
                    }),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { validateAndCreate() },
                enabled = albumName.trim().isNotBlank()
            ) {
                Text("确定")
            }
        },
        dismissButton = {
            Button(
                onClick = onCancel,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Text("取消")
            }
        }
    )
}
