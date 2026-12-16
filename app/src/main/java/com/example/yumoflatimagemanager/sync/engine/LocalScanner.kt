package com.example.yumoflatimagemanager.sync.engine

import com.example.yumoflatimagemanager.data.LocalFile
import com.example.yumoflatimagemanager.sync.UploadTargets

/**
 * 本地扫描：把 [UploadTargets] 定义的 5 个目标目录（tags / tag_groups / tags_recycle /
 * watermarks / config 白名单）扫成 `相对路径 → (size, mtime)`。
 *
 * 复用 [UploadTargets.collectFiles]，保证"同步范围"与既有上传范围**逐字一致**——
 * 尤其是 ADR 0027 的安全红线（绝不递归整个根目录、config 用白名单，排除 sync_state.json 等）
 * 在这里天然继承，不会因新代码另开扫描面而泄露私密相册或同步自己的状态文件。
 */
object LocalScanner {

    /**
     * 扫描全部目标目录，返回 相对路径 → 本地现状。
     * 相对路径即云端路径（`dirName/fileName`），与 [UploadTargets.recordKey] 同一格式。
     */
    fun scan(): Map<String, LocalFile> {
        val result = LinkedHashMap<String, LocalFile>()
        for (target in UploadTargets.all) {
            for (file in UploadTargets.collectFiles(target)) {
                result[UploadTargets.recordKey(target.dirName, file.name)] =
                    LocalFile(file.length(), file.lastModified())
            }
        }
        return result
    }
}
