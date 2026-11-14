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
 * 并发：多路操作可同时进行（如同一轮 reconcile 的若干相册）。按 [Op.id] 分别登记，
 * 对外给出**汇总**（总 done / 总 total）。空 = 空闲（UI 隐藏媒体进度）。
 */
object MediaActivityTracker {

    /** 活动种类（用于文案前缀）。 */
    enum class Kind(val label: String) {
        UPLOAD("上传"),
        DOWNLOAD("下载"),
        SYNC("同步"),
        ATTACH("接入"),
        PIN("固定"),
        RELEASE("上传")
    }

    /** 一路进行中的操作。 */
    private data class Op(val kind: Kind, val done: Int, val total: Int)

    /** 对外汇总：一次性给进度条用的快照。 */
    data class MediaActivity(val label: String, val done: Int, val total: Int) {
        /** 进度 0f..1f；total 未知（0）时返回 null（UI 画不定长）。 */
        val progress: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    }

    private val _ops = MutableStateFlow<Map<String, Op>>(emptyMap())
    private val _activity = MutableStateFlow<MediaActivity?>(null)

    /** 当前媒体活动汇总（null = 无进行中的云媒体操作）。 */
    val activity: StateFlow<MediaActivity?> = _activity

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
        val ops = _ops.value
        _activity.value = if (ops.isEmpty()) {
            null
        } else {
            // 多路并发取汇总：总量相加，标签取第一路（同一时刻多为同类操作）。
            MediaActivity(
                label = ops.values.first().kind.label,
                done = ops.values.sumOf { it.done },
                total = ops.values.sumOf { it.total }
            )
        }
    }
}
