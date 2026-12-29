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

    // ===== 缺陷③：跨批次不串味（点掉 A 的撤回条不得影响 B）=====

    @Test
    fun `点掉A的撤回条 A的完成提示被抑制 但B的撤回条照常弹`() {
        AppMessageBus.clock = { now }
        // 删 a → 撤回条 a（del-photos:aaa）；用户点整条按掉
        AppMessageBus.showAction("已删除1张图片", "撤回", opToken = "del-photos:aaa") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        // a 的完成提示（同 token）必须被抑制
        AppMessageBus.show("已删除1张图片", opToken = "del-photos:aaa", kind = AppMessageBus.NoticeKind.INFO)
        assertThat(AppMessageBus.notice.value).isNull()

        // 删 b → 撤回条 b（不同批次 token）必须照常弹出，用户能点到撤回
        AppMessageBus.showAction("已删除1张图片", "撤回", opToken = "del-photos:bbb") {}
        val b = AppMessageBus.notice.value
        assertThat(b).isNotNull()
        assertThat(b!!.opToken).isEqualTo("del-photos:bbb")
        assertThat(b.actionLabel).isEqualTo("撤回")

        // b 的完成提示不被 a 的抑制波及（抑制只按精确 token 命中）：
        // 必须真的替换掉 b 的撤回条，而不是被静默丢弃or留在交互条上。
        AppMessageBus.show("已删除1张图片", opToken = "del-photos:bbb", kind = AppMessageBus.NoticeKind.INFO)
        val afterB = AppMessageBus.notice.value
        assertThat(afterB).isNotNull()
        assertThat(afterB!!.kind).isEqualTo(AppMessageBus.NoticeKind.INFO)
        assertThat(afterB.actionLabel).isNull()
    }

    @Test
    fun `点掉B后 B的完成提示被抑制 但A不受影响`() {
        AppMessageBus.clock = { now }
        AppMessageBus.showAction("已删除1张图片", "撤回", opToken = "del-photos:bbb") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        // B 的完成提示被抑制
        AppMessageBus.show("已删除1张图片", opToken = "del-photos:bbb", kind = AppMessageBus.NoticeKind.INFO)
        assertThat(AppMessageBus.notice.value).isNull()

        // B 的抑制不影响 A 批次的完成提示
        AppMessageBus.show("已删除1张图片", opToken = "del-photos:aaa", kind = AppMessageBus.NoticeKind.INFO)
        assertThat(AppMessageBus.notice.value).isNotNull()
    }

    @Test
    fun `旧批完成提示不顶掉新批撤回条_yieldToInteractive`() {
        AppMessageBus.clock = { now }
        // 新一批（b）的撤回条正挂在屏幕上，动作绑定到 b 的撤回
        var bUndoHits = 0
        AppMessageBus.showAction("已删除1张图片", "撤回", opToken = "del-photos:bbb") { bUndoHits++ }

        // 旧一批（a）被立即提交之后的完成提示到达：不得覆盖/清掉 b 的撤回条
        AppMessageBus.show(
            "已删除1张图片",
            opToken = "del-photos:aaa",
            kind = AppMessageBus.NoticeKind.INFO,
            yieldToInteractive = true
        )
        val n = AppMessageBus.notice.value
        assertThat(n).isNotNull()
        assertThat(n!!.opToken).isEqualTo("del-photos:bbb")
        // 被避让后 b 的动作必须仍然有效（show 提前返回，没执行 pendingAction=null）
        AppMessageBus.invokeAction()
        assertThat(bUndoHits).isEqualTo(1)
    }

    @Test
    fun `被抑制的完成提示到达时 不能替换掉其他批次正在显示的撤回条`() {
        AppMessageBus.clock = { now }
        // 用户点掉 b 的撤回条 → b 的完成提示进入抑制
        AppMessageBus.showAction("已删除1张图片", "撤回", opToken = "del-photos:bbb") {}
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)

        // 用户又删了 c：c 的撤回条挂在屏幕上
        var cUndoHits = 0
        AppMessageBus.showAction("已删除1张图片", "撤回", opToken = "del-photos:ccc") { cUndoHits++ }

        // b 的完成提示（被抑制）到达：必须静默，且不得清掉/替换 c 的撤回条
        AppMessageBus.show("已删除1张图片", opToken = "del-photos:bbb", kind = AppMessageBus.NoticeKind.INFO)
        assertThat(AppMessageBus.notice.value!!.opToken).isEqualTo("del-photos:ccc")
        AppMessageBus.invokeAction()
        assertThat(cUndoHits).isEqualTo(1)
    }

    @Test
    fun `yieldToInteractive不吞跨族或同批次提示`() {
        AppMessageBus.clock = { now }
        // 屏幕上是删标签的撤回条（不同族）
        AppMessageBus.showAction("已删除 标签X", "撤回", opToken = "del-tag:7") {}
        AppMessageBus.show(
            "已删除1张图片",
            opToken = "del-photos:aaa",
            kind = AppMessageBus.NoticeKind.INFO,
            yieldToInteractive = true
        )
        assertThat(AppMessageBus.notice.value!!.text).isEqualTo("已删除1张图片")

        // 同批次 token 的完成提示也不避让（历史路径：无 yield 标记时才走抑制判断）
        AppMessageBus.showAction("已删除1张图片", "撤回", opToken = "del-photos:aaa") {}
        AppMessageBus.show(
            "已删除1张图片",
            opToken = "del-photos:aaa",
            kind = AppMessageBus.NoticeKind.INFO,
            yieldToInteractive = true
        )
        assertThat(AppMessageBus.notice.value!!.kind).isEqualTo(AppMessageBus.NoticeKind.INFO)
    }

    @Test
    fun `yieldToInteractive只避让交互型不避让纯文字`() {
        AppMessageBus.clock = { now }
        // 屏幕上是另一批次的完成提示（INFO，无动作）
        AppMessageBus.show("已删除1张图片", opToken = "del-photos:aaa", kind = AppMessageBus.NoticeKind.INFO)
        // 新一条 INFO 不该因"同族不同 token"被吞——只有带动作的交互提示才受保护
        AppMessageBus.show(
            "已删除2张图片",
            opToken = "del-photos:bbb",
            kind = AppMessageBus.NoticeKind.INFO,
            yieldToInteractive = true
        )
        assertThat(AppMessageBus.notice.value!!.text).isEqualTo("已删除2张图片")
    }

    @Test
    fun `点掉进行中提示 同token的结果被抑制`() {
        val t0 = 2_000_000L
        AppMessageBus.clock = { t0 }
        // 第一步：长任务进行中（没有动作按钮，kind 默认 INFO）
        AppMessageBus.showIndeterminate("正在移动 3 张图片…", opToken = "move:b1")
        // 用户主动点掉
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)
        // 第二步：同 token 的结果提示 —— 不该再冒出来
        AppMessageBus.show("已移动 3 张图片", opToken = "move:b1")
        assertThat(AppMessageBus.notice.value).isNull()
    }

    @Test
    fun `进行中提示超时消失 结果照常弹`() {
        val t0 = 2_000_000L
        AppMessageBus.clock = { t0 }
        AppMessageBus.showIndeterminate("正在移动 3 张图片…", opToken = "move:b2")
        // 不是用户点掉的：倒计时自然消失不登记抑制
        AppMessageBus.dismiss(AppMessageBus.DismissReason.TIMEOUT)
        AppMessageBus.show("已移动 3 张图片", opToken = "move:b2")
        assertThat(AppMessageBus.notice.value!!.text).isEqualTo("已移动 3 张图片")
    }

    @Test
    fun `点掉进行中提示 后续错误仍照常弹`() {
        val t0 = 2_000_000L
        AppMessageBus.clock = { t0 }
        AppMessageBus.showIndeterminate("正在移动 3 张图片…", opToken = "move:b3")
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)
        AppMessageBus.show(
            "移动失败：存储空间不足",
            opToken = "move:b3",
            kind = AppMessageBus.NoticeKind.ERROR
        )
        val n = AppMessageBus.notice.value
        assertThat(n).isNotNull()
        assertThat(n!!.kind).isEqualTo(AppMessageBus.NoticeKind.ERROR)
    }

    @Test
    fun `长任务持续刷新 抑制窗口随之顺延 但会自然失效`() {
        val t0 = 3_000_000L
        AppMessageBus.clock = { t0 }
        AppMessageBus.showIndeterminate("正在上传 5 张后释放…", opToken = "release-album:long")
        AppMessageBus.dismiss(AppMessageBus.DismissReason.USER_CLICK)
        // 长任务：每隔 10s 一次同 token 的进行中刷新，始终落在抑制窗内
        AppMessageBus.clock = { t0 + 10_000L }
        AppMessageBus.showIndeterminate("正在上传 5 张后释放…", opToken = "release-album:long")
        AppMessageBus.clock = { t0 + 20_000L }
        AppMessageBus.showIndeterminate("正在上传 5 张后释放…", opToken = "release-album:long")
        // 已过最初那 12s 窗口，结果提示仍应被抑制
        AppMessageBus.clock = { t0 + 21_000L }
        AppMessageBus.show("已释放 3 个本地文件（云端保留）", opToken = "release-album:long")
        assertThat(AppMessageBus.notice.value).isNull()
        // 长时间安静后抑制自然失效（有界，不是永久）
        AppMessageBus.clock = { t0 + 600_000L }
        AppMessageBus.show("已释放 3 个本地文件（云端保留）", opToken = "release-album:long")
        assertThat(AppMessageBus.notice.value!!.text).isEqualTo("已释放 3 个本地文件（云端保留）")
    }

}
