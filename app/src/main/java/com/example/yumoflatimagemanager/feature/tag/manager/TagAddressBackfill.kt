package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.model.TagData
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.utils.MediaAddressUtils

/**
 * 标签地址回填（一次性）：为已有身份补上"文件大小"与"文件路径槽"。
 *
 * 背景见 ADR 0006：地址只是缓存，判定走"地址 → 大小校验 → 内容身份"的置信度阶梯。
 * 老标签只有媒体地址、没有大小，阶梯的第二级就无从谈起，因此这里做一次批量回填。
 * 取大小只需读文件属性、不解码图片，成本极低；标志位保证只跑一次。
 */
object TagAddressBackfill {

    private const val TAG = "TagAddressBackfill"

    /**
     * @return 本次补上的大小条数
     */
    suspend fun runIfNeeded(context: Context, tagRepo: TagRepository): Int {
        val config = ConfigManager.readMigrationConfig()
        if (config.isTagAddressBackfillCompleted) return 0

        val allTags = tagRepo.getAllTagData()
        if (allTags.isEmpty()) {
            config.isTagAddressBackfillCompleted = true
            ConfigManager.writeMigrationConfig(config)
            Log.d(TAG, "没有标签，直接标记回填完成")
            return 0
        }

        var changedTags = 0
        var sizeFilled = 0
        var pathFilled = 0

        for (tagData in allTags) {
            var changed = false
            for (hash in tagData.imageHashes.toList()) {
                val addresses = tagData.addressesOf(hash)
                if (addresses.isEmpty()) continue

                val identity = tagData.images.getOrPut(hash) { TagData.ImageIdentity() }

                if (identity.size == null) {
                    for (address in addresses) {
                        val size = MediaAddressUtils.fileSizeOf(context, Uri.parse(address))
                        if (size > 0) {
                            identity.size = size
                            sizeFilled++
                            changed = true
                            break
                        }
                    }
                }

                if (identity.path == null) {
                    for (address in addresses) {
                        val filePath = MediaAddressUtils.resolveFilePath(context, Uri.parse(address))
                        if (!filePath.isNullOrBlank() && !filePath.startsWith("content://")) {
                            identity.path = filePath
                            pathFilled++
                            changed = true
                            break
                        }
                    }
                }
            }
            if (changed) {
                tagRepo.writeTagData(tagData)
                changedTags++
            }
        }

        config.isTagAddressBackfillCompleted = true
        ConfigManager.writeMigrationConfig(config)
        Log.i(TAG, "地址回填完成：改动标签 $changedTags 个，补大小 $sizeFilled 条，补文件路径 $pathFilled 条")
        return sizeFilled
    }
}
