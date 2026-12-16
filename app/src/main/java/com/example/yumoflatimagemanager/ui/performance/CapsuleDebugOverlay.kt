package com.example.yumoflatimagemanager.ui.performance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * **仅 CHROMA 验收构建**：胶囊路径程序化调试浮层。
 *
 * adb input swipe 对胶囊 detectDragGestures 的 MOVE 流极稀疏（一次 600ms swipe 只触发
 * 3 次 onDrag），跟手协程（先备后滚）跑不起来，无法把「预热是否生效」与「手势丢失」
 * 隔离排查。本浮层把每条路径做成按钮，走与真实手势完全相同的宿主回调。
 *
 * 渲染点：MainActivity 内容层顶部（CHROMA 条件内）。正式变体不引用。
 */
@Composable
fun CapsuleDebugOverlay(modifier: Modifier = Modifier) {
        Row(
            modifier = modifier
                .background(Color(0xAA000000))
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
        DebugBtn("跟手到底") {
            ChromaProbe.log("ev=btn name=follow hook=${CapsuleDebugBus.followToEnd != null}")
            CapsuleDebugBus.followToEnd?.invoke()
        }
        DebugBtn("预热跳") {
            ChromaProbe.log("ev=btn name=prewarm hook=${CapsuleDebugBus.jumpWithPrewarm != null}")
            CapsuleDebugBus.jumpWithPrewarm?.invoke()
        }
        DebugBtn("裸跳") {
            ChromaProbe.log("ev=btn name=bare hook=${CapsuleDebugBus.jumpNoPrewarm != null}")
            CapsuleDebugBus.jumpNoPrewarm?.invoke()
        }
        DebugBtn("清低清") {
            ChromaProbe.log("ev=btn name=clear")
            CapsuleDebugBus.clearLowResCache?.invoke()
        }
    }
}

@Composable
private fun DebugBtn(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF444466)),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, color = Color.White)
    }
}
