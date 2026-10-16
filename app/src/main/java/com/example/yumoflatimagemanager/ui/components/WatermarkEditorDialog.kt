package com.example.yumoflatimagemanager.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import androidx.compose.foundation.Image
import coil.compose.AsyncImage
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.data.WatermarkAnchor
import com.example.yumoflatimagemanager.data.WatermarkPreset
import com.example.yumoflatimagemanager.data.WatermarkType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 水印预设编辑对话框。
 *
 * 所有尺寸类参数都是相对目标图片的百分比（ADR 0012）：同一预设在大图小图上的
 * 视觉占比一致；预览与最终渲染共用 [WatermarkUtils.calculateAnchorPosition] 同一套数学。
 */
@Composable
fun WatermarkEditorDialog(
    preset: WatermarkPreset?,
    onSave: (WatermarkPreset) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(preset?.name ?: "") }
    var type by remember { mutableStateOf(preset?.type ?: WatermarkType.TEXT) }
    var text by remember { mutableStateOf(preset?.text ?: "© 2025") }
    var textSizePct by remember { mutableStateOf(preset?.textSizePct ?: 4.4f) }
    var textColor by remember { mutableStateOf(preset?.textColor ?: android.graphics.Color.WHITE) }
    var textBold by remember { mutableStateOf(preset?.textBold ?: false) }
    var imageFile by remember { mutableStateOf(preset?.imageFile) }
    var imageScale by remember { mutableStateOf(preset?.imageScale ?: 0.2f) }
    var alpha by remember { mutableStateOf(preset?.alpha ?: 200) }
    var anchor by remember { mutableStateOf(preset?.anchor ?: WatermarkAnchor.BOTTOM_RIGHT) }
    var offsetXPct by remember { mutableStateOf(preset?.offsetXPct ?: 1.85f) }
    var offsetYPct by remember { mutableStateOf(preset?.offsetYPct ?: 1.85f) }
    val rotation = preset?.rotation ?: 0f

    // 使用便捷的图片选择器工具
    val imagePicker = com.example.yumoflatimagemanager.utils.ImagePickerHelper.rememberImagePicker { uri ->
        imageFile = uri.toString()
    }

    // 示例底图（代码生成，零资源依赖）
    val sampleBitmap = remember { createSampleBitmap() }

    // 预览用素材图：新选的是 content://，已有预设的是素材目录相对文件名
    val previewWatermark = produceState<Bitmap?>(initialValue = null, imageFile) {
        value = imageFile?.let { ref ->
            withContext(Dispatchers.IO) {
                try {
                    if (ref.contains("://")) {
                        context.contentResolver.openInputStream(Uri.parse(ref))?.use {
                            android.graphics.BitmapFactory.decodeStream(it)
                        }
                    } else {
                        val f = java.io.File(
                            com.example.yumoflatimagemanager.utils.StoragePathCompat.getYuMoBoxDirectory(context),
                            "watermarks/$ref"
                        )
                        if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.absolutePath) else null
                    }
                } catch (e: Exception) { null }
            }
        }
    }

    // 实时预览：参数变化即重绘（与最终渲染同一套数学）
    val previewBitmap = remember(
        textSizePct, textColor, textBold, imageScale, alpha, anchor, offsetXPct, offsetYPct,
        rotation, previewWatermark.value, type, text
    ) {
        renderPreview(
            sample = sampleBitmap, type = type, text = text,
            textSizePct = textSizePct, textColor = textColor, textBold = textBold,
            watermarkBitmap = previewWatermark.value, imageScale = imageScale, alpha = alpha,
            anchor = anchor, offsetXPct = offsetXPct, offsetYPct = offsetYPct, rotation = rotation
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (preset == null) "创建水印预设" else "编辑水印预设") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                // 预设名称
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("预设名称") },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(16.dp))

                // 效果预览
                Text("效果预览（示意底图）", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(8.dp))
                Image(
                    bitmap = previewBitmap.asImageBitmap(),
                    contentDescription = "水印效果预览",
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.FillWidth
                )

                Spacer(modifier = Modifier.height(16.dp))

                // 水印类型
                Text("水印类型", style = MaterialTheme.typography.titleSmall)
                Row(modifier = Modifier.fillMaxWidth()) {
                    FilterChip(
                        selected = type == WatermarkType.TEXT,
                        onClick = { type = WatermarkType.TEXT },
                        label = { Text("文字") }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    FilterChip(
                        selected = type == WatermarkType.IMAGE,
                        onClick = { type = WatermarkType.IMAGE },
                        label = { Text("图片") }
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 文字水印参数
                if (type == WatermarkType.TEXT) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        label = { Text("水印文字") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text("文字大小: ${"%.1f".format(textSizePct)}%（相对目标图宽）")
                    Slider(
                        value = textSizePct,
                        onValueChange = { textSizePct = it },
                        valueRange = 1f..20f
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = textBold, onCheckedChange = { textBold = it })
                        Text("加粗")
                    }
                } else {
                    // 图片水印参数
                    if (imageFile != null) {
                        // 显示已选图片预览（素材相对文件名要解析成真实文件给 coil）
                        val displayModel = imageFile!!.let { ref ->
                            if (ref.contains("://")) ref
                            else java.io.File(
                                com.example.yumoflatimagemanager.utils.StoragePathCompat.getYuMoBoxDirectory(context),
                                "watermarks/$ref"
                            )
                        }
                        AsyncImage(
                            model = displayModel,
                            contentDescription = "水印图片",
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .clip(RoundedCornerShape(8.dp))
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row {
                            Button(onClick = { imagePicker.launch() }) {
                                Text("更换图片")
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            TextButton(onClick = { imageFile = null }) {
                                Text("移除图片")
                            }
                        }
                    } else {
                        // 未选择图片
                        Button(
                            onClick = { imagePicker.launch() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("选择水印图片")
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Text("图片缩放: ${(imageScale * 100).toInt()}%（相对目标图宽）")
                    Slider(
                        value = imageScale,
                        onValueChange = { imageScale = it },
                        valueRange = 0.02f..0.6f
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 锚点位置选择
                Text("初始位置（锚点）", style = MaterialTheme.typography.titleSmall)
                WatermarkAnchorSelector(
                    selected = anchor,
                    onSelect = { anchor = it }
                )

                Spacer(modifier = Modifier.height(16.dp))

                // 偏移量（百分比）
                Text("偏移 X: ${"%.1f".format(offsetXPct)}%（相对目标图宽）")
                Slider(
                    value = offsetXPct,
                    onValueChange = { offsetXPct = it },
                    valueRange = 0f..25f
                )

                Text("偏移 Y: ${"%.1f".format(offsetYPct)}%（相对目标图高）")
                Slider(
                    value = offsetYPct,
                    onValueChange = { offsetYPct = it },
                    valueRange = 0f..25f
                )

                Spacer(modifier = Modifier.height(16.dp))

                // 透明度
                Text("默认透明度: ${alpha}")
                Slider(
                    value = alpha.toFloat(),
                    onValueChange = { alpha = it.toInt() },
                    valueRange = 0f..255f
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val newPreset = WatermarkPreset(
                        id = preset?.id ?: 0,
                        name = name,
                        type = type,
                        text = text,
                        textSizePct = textSizePct,
                        textColor = textColor,
                        textBold = textBold,
                        imageFile = imageFile,
                        imageScale = imageScale,
                        alpha = alpha,
                        anchor = anchor,
                        offsetXPct = offsetXPct,
                        offsetYPct = offsetYPct,
                        rotation = rotation
                    )
                    onSave(newPreset)
                },
                enabled = name.isNotBlank() &&
                    ((type == WatermarkType.TEXT && text.isNotBlank()) ||
                     (type == WatermarkType.IMAGE && imageFile != null))
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

/** 代码生成的示意底图：渐变天空 + 太阳 + 山丘，零资源文件 */
private fun createSampleBitmap(): Bitmap {
    val w = 720
    val h = 480
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    paint.shader = LinearGradient(
        0f, 0f, 0f, h * 0.72f,
        0xFF6FA8DC.toInt(), 0xFFB7D7F0.toInt(), Shader.TileMode.CLAMP
    )
    canvas.drawRect(0f, 0f, w.toFloat(), h * 0.72f, paint)

    paint.shader = LinearGradient(
        0f, h * 0.7f, 0f, h.toFloat(),
        0xFF8FBC8F.toInt(), 0xFF556B2F.toInt(), Shader.TileMode.CLAMP
    )
    canvas.drawRect(0f, h * 0.7f, w.toFloat(), h.toFloat(), paint)

    paint.shader = null
    paint.color = 0xFFFFD54F.toInt()
    canvas.drawCircle(w * 0.78f, h * 0.2f, 44f, paint)

    paint.color = 0xFF6B8E6B.toInt()
    val mountain = android.graphics.Path().apply {
        moveTo(0f, h * 0.72f)
        lineTo(w * 0.3f, h * 0.4f)
        lineTo(w * 0.55f, h * 0.72f)
        close()
    }
    canvas.drawPath(mountain, paint)
    paint.color = 0xFF7E9B7E.toInt()
    val mountain2 = android.graphics.Path().apply {
        moveTo(w * 0.4f, h * 0.72f)
        lineTo(w * 0.68f, h * 0.46f)
        lineTo(w * 0.95f, h * 0.72f)
        close()
    }
    canvas.drawPath(mountain2, paint)

    return bmp
}

/** 预览渲染：与 WatermarkUtils 的最终渲染共用同一套数学（锚点/百分比/旋转/透明度） */
private fun renderPreview(
    sample: Bitmap,
    type: WatermarkType,
    text: String,
    textSizePct: Float,
    textColor: Int,
    textBold: Boolean,
    watermarkBitmap: Bitmap?,
    imageScale: Float,
    alpha: Int,
    anchor: WatermarkAnchor,
    offsetXPct: Float,
    offsetYPct: Float,
    rotation: Float
): Bitmap {
    val result = sample.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = Canvas(result)
    val (ax, ay) = com.example.yumoflatimagemanager.media.WatermarkUtils.calculateAnchorPosition(
        imageWidth = result.width,
        imageHeight = result.height,
        anchor = anchor,
        offsetXPct = offsetXPct,
        offsetYPct = offsetYPct
    )

    canvas.save()
    canvas.translate(ax, ay)
    canvas.rotate(rotation)

    if (type == WatermarkType.TEXT) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = result.width * textSizePct / 100f
            this.color = textColor
            this.alpha = alpha
            this.isFakeBoldText = textBold
            this.textAlign = Paint.Align.CENTER
        }
        canvas.drawText(text, 0f, 0f, paint)
    } else if (watermarkBitmap != null) {
        val targetWidth = (result.width * imageScale).toInt()
        val scaleFactor = targetWidth.toFloat() / watermarkBitmap.width
        val targetHeight = (watermarkBitmap.height * scaleFactor).toInt()
        val scaled = Bitmap.createScaledBitmap(watermarkBitmap, targetWidth, targetHeight, true)
        val paint = Paint().apply { this.alpha = alpha }
        canvas.drawBitmap(scaled, -targetWidth / 2f, -targetHeight / 2f, paint)
        scaled.recycle()
    }

    canvas.restore()
    return result
}

@Composable
fun WatermarkAnchorSelector(
    selected: WatermarkAnchor,
    onSelect: (WatermarkAnchor) -> Unit
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            AnchorButton(WatermarkAnchor.TOP_LEFT, selected, onSelect, "左上")
            AnchorButton(WatermarkAnchor.TOP_CENTER, selected, onSelect, "上中")
            AnchorButton(WatermarkAnchor.TOP_RIGHT, selected, onSelect, "右上")
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            AnchorButton(WatermarkAnchor.CENTER_LEFT, selected, onSelect, "左中")
            AnchorButton(WatermarkAnchor.CENTER, selected, onSelect, "中心")
            AnchorButton(WatermarkAnchor.CENTER_RIGHT, selected, onSelect, "右中")
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            AnchorButton(WatermarkAnchor.BOTTOM_LEFT, selected, onSelect, "左下")
            AnchorButton(WatermarkAnchor.BOTTOM_CENTER, selected, onSelect, "下中")
            AnchorButton(WatermarkAnchor.BOTTOM_RIGHT, selected, onSelect, "右下")
        }
    }
}

@Composable
fun AnchorButton(
    anchor: WatermarkAnchor,
    selected: WatermarkAnchor,
    onSelect: (WatermarkAnchor) -> Unit,
    label: String
) {
    FilterChip(
        selected = anchor == selected,
        onClick = { onSelect(anchor) },
        label = { Text(label, fontSize = 12.sp) }
    )
}
