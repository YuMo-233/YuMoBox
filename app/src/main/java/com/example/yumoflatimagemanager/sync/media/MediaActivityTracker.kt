package com.example.yumoflatimagemanager.sync.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 云媒体**活动进度**的全局汇总（只读展示层，不做业务）。
 *
 * 目的：设置页那个进度条此前只反映**配置**同步（`SyncEngine.state`）。用户希望"只要应用确实在跟
 * OneDrive 上传/下载（接入、固定、同步、释放前上传），就能在设置页看到"。这里把各处（接入上传、
 * 按需下载、双向 reconcile、固定、释放前上传）的进行中进度收敛成**一个**可观察值。
 *
 * 与 [com.example.yumoflatimagemanager.ui.components.AppMessageBus]（唯一提示条）的关系：
 * 这是**状态指示器**（进度条），不是第二条提示条。进行中的即时反馈仍走 AppMessageBus；
 * 本对象只负责"给进度条供数"。
 *
 * 并发：多路操作可同时进行（如同一轮 reconcile 的若干相册、后台同步与手点下载撞一起）。
 * 对外按**活动类型分组**输出：**同类多路相加**（同时接入 3 个相册 → 一条"接入 x/y"）、
 * **异类各占一条**（下载 + 同步 → 两行，不串味）。空列表 = 空闲（UI 隐藏媒体进度）。
 */
object MediaActivityTracker {

    /** 活动种类（用于文案前缀）。 */
    enum class Kind(val label: String) {
        UPLOAD("上传"),
        DOWNLOAD("下载"),
        SYNC("同步"),
        ATTACH("接入"),
        PIN("固定"),
        RELEASE("上传"),
        MOVE("移动")
    }

    /** 一路进行中的操作。 */
    internal data class Op(val kind: Kind, val done: Int, val total: Int)

    /** 对外汇总（按类型分组后的一条）：一次性给进度条用的快照。 */
    data class MediaActivity(val kind: Kind, val done: Int, val total: Int) {
        val label: String get() = kind.label
        /** 进度 0f..1f；total 未知（0）时返回 null（UI 画不定长）。 */
        val progress: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    }

    private val _ops = MutableStateFlow<Map<String, Op>>(emptyMap())
    private val _activity = MutableStateFlow<List<MediaActivity>>(emptyList())

    /** 当前媒体活动汇总（按类型分组；空列表 = 无进行中的云媒体操作）。 */
    val activity: StateFlow<List<MediaActivity>> = _activity

    /** 开始一路活动。[id] 由调用方保证唯一（如同一批下载用同一个 id）。 */
    fun begin(id: String, kind: Kind, total: Int) {
        _ops.value = _ops.value + (id to Op(kind, 0, total))
        publish()
    }

    /** 推进某路活动的已处理数。[id] 不存在时忽略（已结束/未登记）。 */
    fun progress(id: String, done: Int) {
        val cur = _ops.value[id] ?: return
        _ops.value = _ops.value + (id to cur.copy(done = done))
        publish()
    }

    /** 结束一路活动（成功/失败/取消都要调，否则进度条永久停留）。 */
    fun finish(id: String) {
        if (id !in _ops.value) return
        _ops.value = _ops.value - id
        publish()
    }

    /** 清空所有活动（异常兜底；正常应由各 [finish] 收尾）。 */
    fun clear() {
        _ops.value = emptyMap()
        publish()
    }

    private fun publish() {
        _activity.value = groupActivities(_ops.value.values.toList())
    }

    /**
     * 纯函数：把多路进行中的操作按 [Kind] 分组——
     * **同类相加**（同时接入 3 个相册 → 一条合计 `done`/`total`），**异类各占一条**（下载与同步分行、不串味）。
     * 输出顺序按 [Kind] 声明序，保证列表渲染稳定不抖动。空输入 → 空列表。
     *
     * 抽成纯函数便于单测/变异测试（合并口径易被改错：把异类也合并会串味，把同类拆开会刷屏）。
     */
    internal fun groupActivities(ops: List<Op>): List<MediaActivity> {
        if (ops.isEmpty()) return emptyList()
        val byKind = LinkedHashMap<Kind, Pair<Int, Int>>()
        for (op in ops) {
            val (d, t) = byKind[op.kind] ?: (0 to 0)
            byKind[op.kind] = (d + op.done) to (t + op.total)
        }
        return Kind.entries.mapNotNull { k -> byKind[k]?.let { (d, t) -> MediaActivity(k, d, t) } }
    }
}
