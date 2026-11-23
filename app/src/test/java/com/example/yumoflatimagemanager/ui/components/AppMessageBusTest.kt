package com.example.yumoflatimagemanager.ui.components

import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test

/**
 * 全局唯一提示总线：单条覆盖、动作回调、清空、进度字段。
 * 对应规则「所有提示走同一条、新覆盖旧、长任务带进度」。
 */
class AppMessageBusTest {

    @Before
    fun reset() {
        AppMessageBus.dismiss()
        AppMessageBus.clearSuppressionsForTest()
        AppMessageBus.clock = { System.currentTimeMillis() }
    }

    @Test
    fun `纯文字提示`() {
        AppMessageBus.show("已删除云端备份")
        val n = AppMessageBus.notice.value
        assertThat(n).isNotNull()
        assertThat(n!!.text).isEqualTo("已删除云端备份")
        assertThat(n.progress).isNull()
        assertThat(n.actionLabel).isNull()
    }

    @Test
    fun `单条常驻 新消息覆盖旧`() {
        AppMessageBus.show("第一条")
        AppMessageBus.show("第二条")
        val all = listOf(AppMessageBus.notice.value!!.text)
        assertThat(all).containsExactly("第二条")
    }

    @Test
    fun `空消息被忽略 不清掉现有提示`() {
        AppMessageBus.show("有效")
        AppMessageBus.show("   ")
        assertThat(AppMessageBus.notice.value!!.text).isEqualTo("有效")
    }

    @Test
    fun `确定进度被夹到0到1`() {
        AppMessageBus.showProgress("接入中 1/2", 0.5f)
        assertThat(AppMessageBus.notice.value!!.progress).isEqualTo(0.5f)
        AppMessageBus.showProgress("超标", 2f)
        assertThat(AppMessageBus.notice.value!!.progress).isEqualTo(1f)
        AppMessageBus.showProgress("负数", -1f)
        assertThat(AppMessageBus.notice.value!!.progress).isEqualTo(0f)
    }

    @Test
    fun `不确定进度progress为空`() {
        AppMessageBus.showIndeterminate("正在取消接入…")
        val n = AppMessageBus.notice.value!!
        assertThat(n.progress).isNull()
        assertThat(n.text).isEqualTo("正在取消接入…")
    }

    @Test
    fun `动作按钮回调只触发一次`() {
        var hits = 0
        AppMessageBus.showAction("已删除 3 张", "撤回") { hits++ }
        assertThat(AppMessageBus.notice.value!!.actionLabel).isEqualTo("撤回")
        AppMessageBus.invokeAction()
        AppMessageBus.invokeAction()
        assertThat(hits).isEqualTo(1)
    }

    @Test
    fun `dismiss清空`() {
        AppMessageBus.show("x")
        AppMessageBus.dismiss()
        assertThat(AppMessageBus.notice.value).isNull()
    }

    @Test
    fun `新提示替换时旧动作不能误触发`() {
        var oldHits = 0
        AppMessageBus.showAction("旧", "撤回") { oldHits++ }
        AppMessageBus.show("新") // 覆盖（无动作）
        AppMessageBus.invokeAction()
        assertThat(oldHits).isEqualTo(0) // 覆盖后旧动作应失效
    }

    // ===== 同操作链抑制（toast-chain-dedupe）=====

    private val now = 1_000_000L

    @Test
    fun `用户点掉撤回条后 同token的成功提示被静默`() {
        AppMessageBus.clock = { now }
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        // 窗口结束，同一操作链的成功提示应被丢弃
        AppMessageBus.show("已删除3张图片", opToken = "del:1", kind = AppMessageBus.NoticeKind.INFO)
        assertThat(AppMessageBus.notice.value).isNull()
    }

    @Test
    fun `超时消失不抑制 后继成功提示照常弹`() {
        AppMessageBus.clock = { now }
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.TIMEOUT)

        AppMessageBus.show("已删除3张图片", opToken = "del:1", kind = AppMessageBus.NoticeKind.INFO)
        assertThat(AppMessageBus.notice.value).isNotNull()
        assertThat(AppMessageBus.notice.value!!.text).isEqualTo("已删除3张图片")
    }

    @Test
    fun `点撤回按钮 不抑制`() {
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.ACTION)
        AppMessageBus.show("已删除3张图片", opToken = "del:1")
        assertThat(AppMessageBus.notice.value).isNotNull()
    }

    @Test
    fun `错误提示永不被抑制`() {
        AppMessageBus.clock = { now }
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        AppMessageBus.show("删除操作失败: x", opToken = "del:1", kind = AppMessageBus.NoticeKind.ERROR)
        assertThat(AppMessageBus.notice.value).isNotNull()
        assertThat(AppMessageBus.notice.value!!.kind).isEqualTo(AppMessageBus.NoticeKind.ERROR)
    }

    @Test
    fun `不同token互不影响`() {
        AppMessageBus.clock = { now }
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        AppMessageBus.show("已删除5张图片", opToken = "del:2", kind = AppMessageBus.NoticeKind.INFO)
        assertThat(AppMessageBus.notice.value).isNotNull()
    }

    @Test
    fun `无token的信息提示不受抑制影响`() {
        AppMessageBus.clock = { now }
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        AppMessageBus.show("已复制3张图片") // 无 token
        assertThat(AppMessageBus.notice.value).isNotNull()
    }

    @Test
    fun `抑制窗口过期后 同token照常弹`() {
        var t = now
        AppMessageBus.clock = { t }
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        // 越过抑制 TTL（= countdownMillis*2）
        t = now + NoticeDurations.countdownMillis * 2 + 1
        AppMessageBus.show("已删除3张图片", opToken = "del:1", kind = AppMessageBus.NoticeKind.INFO)
        assertThat(AppMessageBus.notice.value).isNotNull()
    }

    @Test
    fun `程序性dismiss不抑制`() {
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss() // 默认 PROGRAMMATIC
        AppMessageBus.show("已删除3张图片", opToken = "del:1")
        assertThat(AppMessageBus.notice.value).isNotNull()
    }

    @Test
    fun `仅INFO被抑制 INTERACTIVE不受影响`() {
        AppMessageBus.clock = { now }
        AppMessageBus.showAction("已删除 3 张", "撤回", opToken = "del:1") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        // 同 token 再来一条交互型（有动作按钮）提示不应被吞
        AppMessageBus.showAction("已删除 4 张", "撤回", opToken = "del:1") {}
        assertThat(AppMessageBus.notice.value).isNotNull()
    }
}
