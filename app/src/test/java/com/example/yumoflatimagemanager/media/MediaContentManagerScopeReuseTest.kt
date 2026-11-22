package com.example.yumoflatimagemanager.media

import android.os.Looper
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 守护「release() 之后在同一实例上再 initialize()」这条复用路径。
 *
 * 为什么要这个测试（坑3）：
 * [MediaContentManager.coroutineScope] 是 `var` + @Volatile，release() 里 `cancel()` 它，
 * initialize() 里用 `if (!coroutineScope.isActive) { 重建 }` 补上。这套逻辑在正常使用中
 * 只在「选择器开合复用同一个 manager 实例」时才被走到——如果哪天有人把重建逻辑删了，
 * 全量测试依然全绿（因为其它 898 个用例都不走这条路径），但上线后第二次打开选择器
 * 所有 `coroutineScope.launch` 会**静默不执行**（不跑、不报错），是最难排查的一类潜伏缺陷。
 *
 * 本用例做两件事：
 * 1. 断言重建：release 后 scope 已失效，再次 initialize 后 scope 重新活跃且是**新实例**。
 * 2. 断言真的能干活：re-initialize 后 [MediaContentManager.loadAllMediaAsync] 的后台任务
 *    确实跑完并回调 onMediaChanged——只断 isActive 属于白盒，加上行为断言才能证明
 *    「复用后的 launch 不会静默失效」这一真正要守的东西。
 *
 * 抓变异：删掉 initialize() 里的 `if (!coroutineScope.isActive) { coroutineScope = new }`
 * 后，第 1、2 条断言都会变红（scope 仍是那个已 cancel 的实例 → isActive=false，且
 * launch 被丢弃 → 回调永不触发）。
 */
@RunWith(RobolectricTestRunner::class)
class MediaContentManagerScopeReuseTest {

    /** 反射拿私有 coroutineScope：不想为了测试给生产类开 internal 可见性口子。 */
    private fun scopeOf(manager: MediaContentManager): CoroutineScope {
        val f = MediaContentManager::class.java.getDeclaredField("coroutineScope")
        f.isAccessible = true
        return f.get(manager) as CoroutineScope
    }

    /**
     * 让 Robolectric 的主线程队列动起来，同时给 IO 线程一点真实时间。
     *
     * loadAllMediaAsync 的后半段 `withContext(Dispatchers.Main)` 会投递到主 Looper，
     * 而 Robolectric 默认 PAUSED 模式不会自动跑；必须手动 idle 才能把回调推完。
     * IO 段跑在真实线程池上，所以要「idle + 稍等」反复轮询，不能只 idle 一次。
     */
    private fun pumpUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }

    @Test
    fun `release 后再次 initialize 会重建 scope 且后台任务恢复执行`() {
        val manager = MediaContentManager(RuntimeEnvironment.getApplication())

        manager.initialize()
        val firstScope = scopeOf(manager)
        assertThat(firstScope.isActive).isTrue()

        manager.release()
        // release 之后 isInitialized 归零，scope 被 cancel
        assertThat(manager.isInitialized()).isFalse()
        assertThat(firstScope.isActive).isFalse()

        // —— 同一实例复用（这正是选择器开合的真实路径）——
        manager.initialize()

        // 断言 1：scope 被重建（删掉 initialize 里的重建 if，这里会红）
        val secondScope = scopeOf(manager)
        assertThat(secondScope.isActive).isTrue()
        assertThat(secondScope).isNotSameInstanceAs(firstScope)

        // 断言 2：复用后的后台任务确实跑完（删掉重建 if 时 launch 会被静默丢弃，回调永不触发）
        val latch = CountDownLatch(1)
        manager.setMediaChangeListener(object : MediaContentManager.MediaChangeListener {
            override fun onMediaChanged() {
                latch.countDown()
            }
        })
        manager.loadAllMediaAsync()
        val ran = pumpUntil(5_000) { latch.count == 0L }
        assertThat(ran).isTrue()

        manager.release()
    }
}
