package com.example.yumoflatimagemanager.media

import com.example.yumoflatimagemanager.data.ImageItem

/**
 * 虚拟相册投影：截图/录屏等虚拟相册的"成员判定规则"唯一事实来源。
 *
 * 为什么独立成模块：这套启发式规则此前同时存在于 MediaManager 与 MediaContentManager 两份，
 * 各写一份导致改规则时漏改一处，就会让相册列表的类型判定与详情页筛选结果不一致。
 * 收敛后成员谓词（哪些图算截图/录屏）只有这一处，各调用方共享同一规则，改动只碰这一个文件。
 *
 * 行为等价说明：旧 MediaManager 版多查一个 folderName 参数，但 folderName 恒为 folderPath 的
 * 子串，folderPath 命中即等价命中，故统一为单路径参数不改变判定结果。
 */
object AlbumProjection {

    /**
     * 系统虚拟相册（相机/截图/录屏）——按"目录名"判定。
     * 这类相册**不参与媒体接入云端**（它们是系统概念，跨设备语义不一致；接入会把相机/截图
     * 混成一个云端相册）。接入入口据此过滤（阶段二 P0 规格：按目录名收口）。
     */
    fun isSystemVirtualAlbum(folderPathOrName: String): Boolean {
        val p = folderPathOrName.lowercase()
        val isCamera = p.contains("camera") || p.contains("相机")
        return isCamera || isScreenshotFolder(folderPathOrName) || isScreenRecordingFolder(folderPathOrName)
    }

    /**
     * 判断文件夹路径是否属于"截图"类，适配不同机型的截图路径。
     * 传完整路径即可（文件夹名是其子串）。
     */
    fun isScreenshotFolder(folderPath: String): Boolean {
        val p = folderPath.lowercase()
        return p.contains("截图") ||
               p.contains("screenshot") ||
               p.contains("screen_shot") ||
               p.contains("screen-shot") ||
               p.contains("screenshots") ||
               p.contains("截屏") ||
               p.contains("capture")
    }

    /**
     * 判断文件夹路径是否属于"录屏"类，适配不同机型的录屏路径。
     * 传完整路径即可（文件夹名是其子串）。
     */
    fun isScreenRecordingFolder(folderPath: String): Boolean {
        val p = folderPath.lowercase()
        return p.contains("录屏") ||
               p.contains("屏幕录制") ||
               p.contains("screenrecording") ||
               p.contains("screenrecord") ||
               p.contains("screen recording") ||
               p.contains("screen record") ||
               p.contains("screen-recording") ||
               p.contains("screen-record") ||
               p.contains("recording") && p.contains("screen") ||
               p.contains("record") && p.contains("screen") ||
               p.contains("screen_video") ||
               p.contains("screen video")
    }

    /**
     * 判断文件名是否属于"录屏"文件：部分机型把录屏标记放在文件名而非文件夹名里。
     * 判定规则与文件夹版一致，故直接复用。
     */
    fun isScreenRecordingFile(fileName: String): Boolean = isScreenRecordingFolder(fileName)

    /** 截图成员谓词：非视频且所在文件夹命中截图规则。 */
    fun isScreenshotItem(item: ImageItem): Boolean =
        !item.isVideo && isScreenshotFolder(item.albumId ?: "")

    /** 录屏成员谓词：视频且所在文件夹/文件名命中录屏规则。 */
    fun isScreenRecordingItem(item: ImageItem): Boolean =
        item.isVideo && (isScreenRecordingFolder(item.albumId ?: "") || isScreenRecordingFile(item.name ?: ""))
}

// select-tests package scope evidence: only main-source change inside media package
