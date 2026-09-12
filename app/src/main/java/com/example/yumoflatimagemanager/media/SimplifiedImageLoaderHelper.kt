/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.media

import android.content.Context
import android.net.Uri

/**
 * 简化的图片加载辅助（瘦身版）。
 *
 * 历史说明：本类曾维护一套自研内存 LruCache（30% 堆）+ 200MB 磁盘缓存 + 预加载逻辑，
 * 但网格/封面主加载路径走 Coil，从不读这套缓存——纯"只写不读"的孤儿缓存（ADR-0001 已确认）。
 * 本次瘦身删除了整条自研缓存链与预加载，只保留大图查看器真正在用的 Glide 加载辅助。
 */
object SimplifiedImageLoaderHelper {

    /**
     * 加载长图片并实时调整分辨率（简化版本）
     */
    fun loadLongImageWithRealTimeResolution(
        context: Context,
        uri: Uri,
        aspectRatio: Float,
        currentScale: Float,
        onSuccess: (android.graphics.Bitmap) -> Unit,
        onError: (String) -> Unit
    ) {
        // 简化版本直接使用Glide加载
        com.bumptech.glide.Glide.with(context)
            .asBitmap()
            .load(uri)
            .into(object : com.bumptech.glide.request.target.CustomTarget<android.graphics.Bitmap>() {
                override fun onResourceReady(resource: android.graphics.Bitmap, transition: com.bumptech.glide.request.transition.Transition<in android.graphics.Bitmap>?) {
                    onSuccess(resource)
                }
                override fun onLoadFailed(errorDrawable: android.graphics.drawable.Drawable?) {
                    onError("Failed to load image")
                }
                override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {
                    // 清理资源
                }
            })
    }

    /**
     * 动态分辨率加载图片（简化版本）
     */
    fun loadImageWithDynamicResolution(
        context: Context,
        uri: Uri,
        scale: Float,
        onSuccess: (android.graphics.Bitmap) -> Unit,
        onError: (String) -> Unit
    ) {
        // 简化版本直接使用Glide加载
        com.bumptech.glide.Glide.with(context)
            .asBitmap()
            .load(uri)
            .into(object : com.bumptech.glide.request.target.CustomTarget<android.graphics.Bitmap>() {
                override fun onResourceReady(resource: android.graphics.Bitmap, transition: com.bumptech.glide.request.transition.Transition<in android.graphics.Bitmap>?) {
                    onSuccess(resource)
                }
                override fun onLoadFailed(errorDrawable: android.graphics.drawable.Drawable?) {
                    onError("Failed to load image")
                }
                override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {
                    // 清理资源
                }
            })
    }
}
