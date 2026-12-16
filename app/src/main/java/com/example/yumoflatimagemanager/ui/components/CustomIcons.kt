/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.materialIcon
import androidx.compose.material.icons.materialPath
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * 自定义图标集合
 */
object CustomIcons {
    /**
     * 预览/全屏图标
     * 左上角和右下角有L形状的图标
     */
    val Preview: ImageVector
        get() {
            if (_preview != null) {
                return _preview!!
            }
            _preview = materialIcon(name = "Filled.Preview") {
                // 左上角的L形状
                materialPath {
                    // 垂直线（上部分）
                    moveTo(4f, 4f)
                    lineTo(4f, 10f)
                    lineTo(6f, 10f)
                    lineTo(6f, 6f)
                    // 水平线（左部分）
                    lineTo(10f, 6f)
                    lineTo(10f, 4f)
                    lineTo(4f, 4f)
                    close()
                }
                // 右下角的L形状（旋转180度）
                materialPath {
                    // 垂直线（下部分）
                    moveTo(20f, 20f)
                    lineTo(20f, 14f)
                    lineTo(18f, 14f)
                    lineTo(18f, 18f)
                    // 水平线（右部分）
                    lineTo(14f, 18f)
                    lineTo(14f, 20f)
                    lineTo(20f, 20f)
                    close()
                }
            }
            return _preview!!
        }

    private var _preview: ImageVector? = null

    /**
     * OneDrive 风格云朵（对齐参考图）：灰填充 + 细蓝描边的实心云，**左重右轻**的刻意不对称
     * （左侧大圆鼓、右侧小圆弧收尾），比 Material 的正圆云更有"精致感"。
     *
     * 用 Fill 路径 + stroke 描边：`materialIcon` 只给填充路径，描边在调用处以 `Modifier.border` 不可行
     * （border 是矩形/圆角），故这里用两条路径——外层描边色云 + 内层填充色云（内层略小）。
     */
    val CloudFill: ImageVector
        get() {
            if (_cloudFill != null) return _cloudFill!!
            _cloudFill = materialIcon(name = "Filled.CloudFill") {
                // 云体：左侧大弧（重）+ 右侧小弧（轻），底部平收
                materialPath {
                    moveTo(6.5f, 19f)
                    // 左下起 → 左侧大鼓包
                    curveTo(3.46f, 19f, 1.5f, 16.9f, 1.5f, 14.2f)
                    curveTo(1.5f, 11.8f, 3.1f, 9.9f, 5.4f, 9.5f)
                    // 左中隆起（更高的那个鼓包，视觉重心）
                    curveTo(6.0f, 6.6f, 8.6f, 4.5f, 11.8f, 4.5f)
                    curveTo(14.6f, 4.5f, 17.0f, 6.1f, 18.1f, 8.4f)
                    // 右侧小鼓包（收得急，视觉轻）
                    curveTo(20.9f, 8.7f, 22.5f, 10.9f, 22.5f, 13.7f)
                    curveTo(22.5f, 16.7f, 20.2f, 19f, 17.2f, 19f)
                    close()
                }
            }
            return _cloudFill!!
        }

    private var _cloudFill: ImageVector? = null
}

