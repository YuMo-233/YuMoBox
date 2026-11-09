package com.example.yumoflatimagemanager.utils

import android.content.Context
import android.widget.Toast
import com.example.yumoflatimagemanager.data.ImageItem

/**
 * 云图守卫（阶段二，仅图片）。
 *
 * 纯云项（[ImageItem.isCloudOnly]）本机没有文件，其 `uri` 是合成协议。分享 / 复制 / 移动 /
 * 删除 / 打水印 / 改时间等**依赖真实文件**的本地动作对它无意义：直接使用合成 uri 会静默失败
 * （openInputStream 返回 null），或被误当作地址写进标签档案。
 *
 * 统一在此剔除，避免每个调用点各写一遍 `isCloudOnly` 判断、也避免漏掉某一处。
 * （P0 是"只读显示"阶段，这些动作对云图一律先拒绝；P1/P2 会让"未下载的云图"先下载或走云端删除。）
 */
object CloudGuard {

    /** 把列表里的纯云项剔除；[context] 非空且有剔除时弹一次提示。 */
    fun localOnly(
        context: Context?,
        items: List<ImageItem>,
        action: String
    ): List<ImageItem> {
        val cloudCount = items.count { it.isCloudOnly }
        if (cloudCount == 0) return items
        if (context != null) {
            Toast.makeText(
                context,
                "已跳过 $cloudCount 张云图（尚未下载，$action 需要本地文件）",
                Toast.LENGTH_SHORT
            ).show()
        }
        return items.filterNot { it.isCloudOnly }
    }
}
