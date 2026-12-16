package com.example.yumoflatimagemanager.testutil

import com.example.yumoflatimagemanager.utils.SyncRoot
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.robolectric.shadows.ShadowEnvironment

/**
 * 把 Robolectric 的「外部存储」指到本用例专属的临时目录（ADR 0029）。
 *
 * 为什么必须做：`StoragePathCompat.getYuMoBoxDirectory()` 直接读
 * `Environment.getExternalStorageDirectory()`，文件层（TagFileManager / ConfigManager /
 * TagRecycleManager）都落在它下面。不隔离的话，测试之间会共享同一虚拟目录、互相串味，
 * 也无法断言「写到了哪」。虽然 Robolectric 的默认目录本身是 host 临时目录（不会污染真机），
 * 但显式指定能让每个用例从空目录开始。
 *
 * 用法：`@get:Rule val storage = TempExternalStorageRule()`
 */
class TempExternalStorageRule : ExternalResource() {
    val folder = TemporaryFolder()

    override fun before() {
        folder.create()
        ShadowEnvironment.setExternalStorageDirectory(folder.root.toPath())
        // StoragePathCompat.getYuMoBoxDirectory 会在外部存储下建 SyncRoot.ROOT_NAME/（debug 构建为 YuMoBox_Debug）
        folder.newFolder(SyncRoot.ROOT_NAME)
    }

    override fun after() {
        folder.delete()
    }
}
