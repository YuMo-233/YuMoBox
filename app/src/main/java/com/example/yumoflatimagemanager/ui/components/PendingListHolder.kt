package com.example.yumoflatimagemanager.ui.components

/**
 * 进程内传递的待展示列表 + 归属令牌。
 *
 * 详情页的图片列表不走 Intent extras（大相册会撑到 215KB+ 触发 TransactionTooLargeException），
 * 而是进程内静态引用，`start()` 写、`onDestroy()` 清。这两个动作属于**不同 Activity 实例**，
 * 快速连点两个缩略图时相对顺序是乱的：
 *
 * ```
 * 点击① → start() 写 A → 启动 Activity#1
 * 点击② → start() 写 B                    ← 覆盖
 *         Activity#1.onCreate 读到 B
 *         Activity#1.onDestroy → 清空 → null
 *         Activity#2.onCreate 读到 null，但 position 来自它自己的 intent
 * ```
 *
 * 结果是空列表 + 非零位置，界面上就是计数器 `5/0`，点「信息」还会因裸下标越界崩溃。
 *
 * 令牌把"我写的那一份"与"我能清的那一份"绑在一起：`start()` 自增并返回本版令牌，
 * 退出时只有令牌仍等于当前值的持有者才能清。这样上面那段交错根本无法表达出来。
 *
 * @param T 列表元素类型（实际用 `android.net.Uri`）
 */
internal class PendingListHolder<T> {

    @Volatile
    private var items: List<T>? = null

    @Volatile
    private var token: Int = 0

    /** 覆盖为新列表，返回这一版的令牌；调用方需记住它在退出时用。 */
    @Synchronized
    fun publish(list: List<T>): Int {
        token += 1
        items = list
        return token
    }

    /** 取当前列表；没有则空列表（进程被杀的冷恢复场景）。 */
    fun peek(): List<T> = items ?: emptyList()

    /**
     * 释放本实例认领的那一版。
     *
     * @return true 表示确实清了；false 表示期间有人 [publish] 了新列表，那份不归我清。
     */
    @Synchronized
    fun release(ownerToken: Int): Boolean {
        if (ownerToken != token) return false
        items = null
        return true
    }

    /** 当前版本号，仅用于测试断言。 */
    @Synchronized
    fun currentToken(): Int = token
}
