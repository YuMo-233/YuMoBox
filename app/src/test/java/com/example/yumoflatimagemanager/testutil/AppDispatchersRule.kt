package com.example.yumoflatimagemanager.testutil

import com.example.yumoflatimagemanager.common.AppDispatchers
import org.junit.rules.ExternalResource

/**
 * 每个用例结束后把 [AppDispatchers] 还原为真实调度器（ADR 0029）。
 * 防止某个用例替换了 dispatcher 之后污染后续用例（全局可变状态跨用例泄漏）。
 *
 * 用法：`@get:Rule val dispatchers = AppDispatchersRule()`
 */
class AppDispatchersRule : ExternalResource() {
    override fun after() {
        AppDispatchers.resetForTest()
    }
}
