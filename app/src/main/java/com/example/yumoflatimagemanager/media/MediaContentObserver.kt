package com.example.yumoflatimagemanager.media

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log

/**
 * 媒体内容观察者，用于监听媒体文件的变化
 * 这是一种更现代、更可靠的监听媒体变化的方式
 */
class MediaContentObserver(
    private val context: Context,
    private val onMediaChanged: () -> Unit
) : ContentObserver(Handler(Looper.getMainLooper())) {

    companion object {
        private const val TAG = "MediaContentObserver"
        private const val DEBOUNCE_DELAY_MS = 1000L // 防抖延迟时间
    }

    private var debounceHandler: Handler = Handler(Looper.getMainLooper())
    private var debounceRunnable: Runnable? = null

    /**
     * 当观察到的内容发生变化时调用
     */
    override fun onChange(selfChange: Boolean, uri: Uri?) {
        super.onChange(selfChange, uri)
        
        // 取消之前的防抖任务
        debounceRunnable?.let {
            debounceHandler.removeCallbacks(it)
        }
        
        // 创建新的防抖任务
        debounceRunnable = Runnable {
            Log.d(TAG, "触发媒体内容更新，URI: $uri")
            // 当媒体内容变化时，调用回调函数
            onMediaChanged()
        }
        
        // 延迟执行，实现防抖效果
        debounceHandler.postDelayed(debounceRunnable!!, DEBOUNCE_DELAY_MS)
    }

    /**
     * 注册内容观察者
     */
    fun register() {
        // 监听图片和视频的变化
        context.contentResolver.registerContentObserver(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            true, // 监听子目录
            this
        )
        
        context.contentResolver.registerContentObserver(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            true, // 监听子目录
            this
        )
        
        // 监听所有文件的变化，确保能够捕获到所有媒体文件的变化
        context.contentResolver.registerContentObserver(
            MediaStore.Files.getContentUri("external"),
            true, // 监听子目录
            this
        )
        
        Log.d(TAG, "内容观察者已注册")
    }

    /**
     * 注销内容观察者
     */
    fun unregister() {
        // 取消所有未执行的防抖任务
        debounceRunnable?.let {
            debounceHandler.removeCallbacks(it)
        }
        
        context.contentResolver.unregisterContentObserver(this)
        Log.d(TAG, "内容观察者已注销")
    }
}