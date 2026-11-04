package com.example.yumoflatimagemanager.common

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 协程调度器的统一注入点（ADR 0029）。
 *
 * 默认值就是真实的 [Dispatchers]，因此未被测试覆盖时，行为与直接写 `Dispatchers.IO/Main`
 * 完全等价——生产路径零行为变化。
 *
 * 测试通过 `AppDispatchers.io = StandardTestDispatcher(...)` 之类替换，使依赖协程的业务逻辑
 * 能在 `runTest` 里确定性推进，而不是看真实线程调度运气。用完必须在 `@After` 调 [resetForTest]
 * 还原，避免跨用例泄漏（见 testutil/AppDispatchersRule）。
 *
 * 注意：本批次只把「首批测试真正需要控制」的调用点改为读这里，不做全仓替换
 * （全仓 Dispatchers.IO/Main 共 260 处，属独立后续批次）。
 */
object AppDispatchers {
    @Volatile var io: CoroutineDispatcher = Dispatchers.IO
    @Volatile var main: CoroutineDispatcher = Dispatchers.Main
    @Volatile var default: CoroutineDispatcher = Dispatchers.Default

    @VisibleForTesting
    fun resetForTest() {
        io = Dispatchers.IO
        main = Dispatchers.Main
        default = Dispatchers.Default
    }
}
