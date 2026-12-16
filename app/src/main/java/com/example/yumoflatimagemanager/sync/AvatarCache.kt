package com.example.yumoflatimagemanager.sync

/**
 * 头像缓存的纯逻辑边界：只负责"多大的头像值得缓存"。
 * SharedPreferences 里存的是 Base64 字符串，体量越大读写越慢，故设上限。
 * 无 Android 依赖，便于 JVM 单测。
 */
object AvatarCache {
    /** 单个头像缓存上限（原始字节）。超过则不写缓存，下次仍从网络取。 */
    const val MAX_BYTES = 256 * 1024

    /** 该大小的头像是否允许写入缓存。 */
    fun shouldCache(sizeBytes: Int): Boolean = sizeBytes in 1..MAX_BYTES
}
