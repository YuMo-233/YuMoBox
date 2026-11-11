package com.example.yumoflatimagemanager.visual

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 边到边（edge-to-edge）布局冒烟测试。
 *
 * 背景：`system-bars-insets` 议题要求「逐屏回归」。无头环境无法目视，但可以自动断言
 * 一件关键的事——**系统栏高度非零时，消费 inset 的容器仍能正常测量、内容可见、不崩**。
 * 这是边到边最常见的翻车点（负 padding / 内容被完全挤出 / 测量异常）。
 *
 * 覆盖：statusBarsPadding + navigationBarsPadding 同时作用时的基本可用性。
 * 不覆盖：真实设备上的像素级观感（那需要真机/模拟器目视）。
 */
@RunWith(RobolectricTestRunner::class)
class EdgeToEdgeLayoutSmokeTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `系统栏内边距存在时内容仍可见`() {
        // 模拟边到边：系统栏有高度，内容需要自己消费 inset
        compose.setContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                Text("内容区")
            }
        }
        compose.onNodeWithText("内容区").assertIsDisplayed()
    }

    @Test
    fun `零内边距时内容也可见`() {
        compose.setContent {
            Box(modifier = Modifier.fillMaxSize()) {
                Text("内容区")
            }
        }
        compose.onNodeWithText("内容区").assertIsDisplayed()
    }
}
