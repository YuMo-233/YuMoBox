package com.example.yumoflatimagemanager.testutil

import com.example.yumoflatimagemanager.data.MenuOrderRepository
import com.example.yumoflatimagemanager.data.PreferencesManager
import com.example.yumoflatimagemanager.data.local.AppDatabase
import com.example.yumoflatimagemanager.data.model.TagFileManager
import com.example.yumoflatimagemanager.data.model.TagGroupFileManager
import org.junit.rules.ExternalResource

/**
 * 每个用例前后重置全局单例（ADR 0029）。
 *
 * 这些单例（object / 双检锁）在同一个测试 JVM 内跨用例共享内存态，
 * 不重置会导致「上个用例写入的标签/偏好残留到下一个用例」。
 * 磁盘文件由各用例自己用 Robolectric 的临时目录隔离，这里只清内存。
 *
 * 用法：`@get:Rule val singletons = SingletonResetRule()`
 */
class SingletonResetRule : ExternalResource() {
    override fun before() {
        reset()
    }

    override fun after() {
        reset()
    }

    private fun reset() {
        AppDatabase.resetForTest()
        PreferencesManager.resetForTest()
        MenuOrderRepository.resetForTest()
        TagFileManager.resetForTest()
        TagGroupFileManager.resetForTest()
    }
}
