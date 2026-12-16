package com.example.yumoflatimagemanager.ui.performance

import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.snapshotFlow
import com.example.yumoflatimagemanager.AppApplication
import com.example.yumoflatimagemanager.debug.DebugAlbumGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * 色度捕捉验收探针（仅 chroma 变体生效）。
 *
 * 用两种高饱和色把"未加载"与"加载中就绪"变成可程序化判定的信号：
 * - 未加载占位 = [CHROMA_MAGENTA]：封面/网格缩略图/视频占位没内容时显示。
 * - 点击未就绪 = [CHROMA_RED]：大图页内容到位前，整页背景是纯红。
 *
 * 判定不靠截图或多模态模型，而是靠"这些颜色什么时候从屏幕上消失"：
 * 每次绘制都会回传该格当前是否处于洋红态，探针据此记录清零时刻。
 *
 * **只动运行时内存里的占位色**，不读写任何用户图片文件、缩略图缓存或数据库。
 *
 * 隔离：所有调用点都在 `if (BuildConfig.CHROMA)` 守卫内，其余变体不执行任何探针逻辑；
 * 命令接收器只存在于 chroma 源集，正式包清单里没有这个组件。
 */
object ChromaProbe {

    /** 未加载占位色（洋红）。 */
    const val CHROMA_MAGENTA: Int = 0xFFFF00FF.toInt()

    /** 点击未就绪色（纯红）。 */
    const val CHROMA_RED: Int = 0xFFFF0000.toInt()

    const val TAG = "Chroma"

    /** 单格未加载态。key 为图片 model 的字符串形式。 */
    private class CellState(val kind: String, var magenta: Boolean)

    /** 当前在屏幕上绘制过的格子：只有真的画了才入表，预组合但未上屏的格子不参与。 */
    private val liveCells = LinkedHashMap<String, CellState>()

    /** 已知可见格的窗口坐标，供宿主脚本随机点选。 */
    private val cellBounds = LinkedHashMap<String, IntArray>()

    /** 模糊占位出现的时刻（t_blur），用于"模糊→清晰"耗时。 */
    private val blurAtMs = HashMap<String, Long>()

    /** 场景五：已打过 cell_first 事件的格子（每格一次，防重复计数）。 */
    private val firstSeenLogged = HashSet<String>()

    /** 场景五：格子首帧为洋红的时刻，用于统计洋红停留时长。 */
    private val magentaSinceMs = HashMap<String, Long>()

    /** 洋红格数时间序列的去重游标（见 onCellDraw 的 magenta_t 事件）。 */
    private var lastMagentaCount = -1

    /** 本轮计时臂。清零判定只对当前臂生效。 */
    private class Arm(val name: String, val startMs: Long)

    private var arm: Arm? = null
    private var hadMagentaInArm = false
    private var clearRecordedForArm = false

    private val processStartUptimeMs: Long by lazy { Process.getStartUptimeMillis() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var gridState: LazyGridState? = null
    private var gridSpanCount: Int = 1
    private var scrollJob: Job? = null
    private var idleWatcher: Job? = null

    /** 位置口径停稳静置阈值：滚了才算数，静置这么久没动 = 停稳。 */
    private val IDLE_SETTLE_MS = 120L

    private var frameSampling = false
    private var frameCallback: Choreographer.FrameCallback? = null
    private var lastFrameNanos = 0L
    private val frameIntervalsMs = ArrayList<Long>(1024)

    private var firstMainResume = true
    private var viewerWasOpened = false
    /** 最近一次 onMainResume 实际分类（cold_start / warm_resume / back_home）。 */
    private var lastResumeTag = "cold_start"

    private var viewerT0Ms = 0L
    /** 本次大图会话是否已记过清晰图上屏（一次打开只记第一次）。 */
    private var viewerSharpDone = false

    /**
     * 事件回传缓冲（**不依赖 logcat**）。
     *
     * vivo 的 ROM 会对非 debuggable 包做日志抑制：同样的代码、同样的 Log.w，
     * 包一改成 isDebuggable=true 才能从 logcat 看到，改回去就整包静默。而验收必须
     * 测真实性能（debuggable 会让 ART 走解释执行，冷启动劣化 ~3 倍），不能靠
     * debuggable 换日志。所以事件在进程内留一份，由宿主用 `content call` 的返回值直接取走。
     *
     * 只存字符串，上限 [MAX_EVENTS] 条，环形淘汰；不影响任何图片数据。
     */
    private const val MAX_EVENTS = 400
    private val eventLog = ArrayList<String>()
    /** 每类事件只保留最后一条：宿主通常只关心"某事件的最新一次"。 */
    private val lastByKind = HashMap<String, String>()

    /** 供其它类在 CHROMA 下打点（保持事件通道单一，进入同一环形缓冲）。 */
    fun log(message: String) {
        // logcat 仍然打（debuggable 环境/别的机型可用），但事件真源是下面的缓冲。
        Log.w(TAG, message)
        val stamped = "t=${now() - processStartUptimeMs} $message"
        synchronized(eventLog) {
            eventLog.add(stamped)
            if (eventLog.size > MAX_EVENTS) eventLog.removeAt(0)
        }
        val kind = message.substringAfter("ev=", "").substringBefore(' ')
        if (kind.isNotEmpty()) {
            synchronized(eventLog) { lastByKind[kind] = stamped }
        }
    }

    /**
     * 宿主读取入口：`content call --method 'dump'` 返回全部事件（换行分隔）。
     * 返回后不清空——宿主自己记录已消费到的下标，重复读无害。
     */
    fun dumpEvents(): String = synchronized(eventLog) { eventLog.joinToString("\n") }

    /**
     * 取最新一条某类事件，例如 `get:clear` → `ev=clear name=cold_start ms=433 cells=12`。
     * 没有则返回空串。
     */
    fun eventOfKind(kind: String): String = synchronized(eventLog) { lastByKind[kind] ?: "" }

    /** 清空事件缓冲（仅内存，不碰任何图片文件）。 */
    fun clearEvents() {
        synchronized(eventLog) {
            eventLog.clear()
            lastByKind.clear()
        }
    }

    private fun now(): Long = SystemClock.uptimeMillis()

    // ------------------------------------------------------------------
    // 格子状态：洋红出现 / 消失
    // ------------------------------------------------------------------

    /**
     * 每帧绘制时回传该格状态。[magenta] = true 表示这一帧画的是洋红占位。
     *
     * 只在状态翻转时做判定，避免每帧都扫全表；状态没变时只更新不检查。
     */
    fun onCellDraw(key: Any?, kind: String, magenta: Boolean) {
        val k = keyText(key) ?: return
        val prev = liveCells[k]
        val changed = prev == null || prev.magenta != magenta
        if (prev == null) {
            liveCells[k] = CellState(kind, magenta)
        } else {
            prev.magenta = magenta
        }
        if (changed) {
            // 取证：内容态翻回洋红（非首次出现的格子）——瞬跳/收尾后残帧的典型形态。
            if (prev != null && !prev.magenta && magenta) {
                log("ev=regress key=${k.takeLast(24)}")
            }
            // 洋红 → 有内容 的停留时长（首帧就出内容的格子不产生样本）。
            if (prev != null && prev.magenta && !magenta) {
                val t0 = magentaSinceMs.remove(k)
                if (t0 != null) {
                    log("ev=magenta_gone ms=${now() - t0} key=${k.takeLast(24)}")
                }
            }
            // 洋红格数**变化**时记一条时间序列：脚本侧"瞬间快照"会错过峰值
            //（content call 本身几百毫秒，采样时洋红早已翻掉），用户肉眼看到
            // 半屏洋红而脚本报 1~2 个就是这个错位。逐次变化记录才能还原峰值。
            // 口径 = **屏内可见**：liveCells 里滚出屏的格子靠 onCellGone 剔除，
            // 拖动中组合销毁滞后，会把早已出屏的洋红格一直数进去（实测峰值
            // 96 格 > 屏容 40 格的假象就是这么来的）。只数有 bounds 且 bounds
            // 与窗口相交的格子，与肉眼一致。
            val n = visibleMagentaCount()
            if (n != lastMagentaCount) {
                lastMagentaCount = n
                val sample = if (n in 1..4) visibleMagentaKeys().joinToString(",") { it.takeLast(10) } else ""
                val visSpan = gridState?.layoutInfo?.visibleItemsInfo?.let { vi ->
                    if (vi.isEmpty()) "" else "${vi.first().index}-${vi.last().index}"
                } ?: ""
                log("ev=magenta_t n=$n t=${now()} k=$sample vis=$visSpan")
            }
            evaluateClear()
        }
    }

    /** 格子离开组合（滚出屏幕/销毁）：从表里剔除，避免离屏格子把清零时刻无限推迟。 */
    fun onCellGone(key: Any?) {
        val k = keyText(key) ?: return
        liveCells.remove(k)
        cellBounds.remove(k)
        blurAtMs.remove(k)
        magentaSinceMs.remove(k)
    }

    /** 低清模糊占位首次垫底：记 t_blur（同格只记第一次，HOLD↔LOAD 抖动不重复计）。 */
    fun onCellBlurShown(key: Any?) {
        val k = keyText(key) ?: return
        if (!blurAtMs.containsKey(k)) blurAtMs[k] = now()
    }

    /** 清晰图落定：有 t_blur 则输出两者差值，没有则说明这张图没垫过模糊（缓存命中直出）。 */
    fun onCellSharp(key: Any?) {
        val k = keyText(key) ?: return
        val t0 = blurAtMs.remove(k) ?: return
        log("ev=blur_to_sharp ms=${now() - t0} key=${k.takeLast(24)}")
    }

    /** 记录格子所在窗口坐标，供 `cmd=tap` 随机点选。 */
    fun onCellBounds(key: Any?, left: Int, top: Int, right: Int, bottom: Int) {
        val k = keyText(key) ?: return
        cellBounds[k] = intArrayOf(left, top, right, bottom)
        noteFirstVisible(k)
    }

    /**
     * 场景五：以**格子真正被放置到窗口**（onGloballyPositioned 上报坐标）的那一帧作为
     * "用户第一次看见它"的口径，记录当时画的是洋红还是内容。
     *
     * 为什么不用组合首帧：LazyGrid 会预组合视口外几十格（远多于屏幕上真正显示的 12~20 格），
     * 那些格子从不参与布局、用户根本看不见；按组合统计会把大量"看不见的洋红"混进分子，
     * 得出与实际观感无关的数字。放置在布局阶段发生，是可靠的"已上屏"信号。
     * 反过来也不能"上屏且已有 bounds"才统计——洋红格恰恰最先上屏（低清没到），
     * 用 bounds 存在与否当门槛会把要抓的问题格全部过滤成假绿。
     */
    private fun noteFirstVisible(k: String) {
        if (k in firstSeenLogged) return
        firstSeenLogged.add(k)
        val magenta = liveCells[k]?.magenta ?: false
        log(
            if (magenta) "ev=cell_first state=magenta key=${k.takeLast(24)}"
            else "ev=cell_first state=content key=${k.takeLast(24)}"
        )
        if (magenta) magentaSinceMs[k] = now()
    }

    private fun evaluateClear() {
        val current = arm ?: return
        if (clearRecordedForArm) return
        val hasMagenta = liveCells.values.any { it.magenta }
        if (hasMagenta) {
            hadMagentaInArm = true
            return
        }
        // 从未出现过洋红的臂（热启动缓存全命中）视为 0ms 达标，但要至少有一格真的画过内容。
        if (!hadMagentaInArm && liveCells.isEmpty()) return
        clearRecordedForArm = true
        log("ev=clear name=${current.name} ms=${now() - current.startMs} cells=${liveCells.size}")
    }

    private fun armStart(name: String, startMs: Long) {
        arm = Arm(name, startMs)
        hadMagentaInArm = false
        clearRecordedForArm = false
        log("ev=arm name=$name t0=$startMs")
        // 起动瞬间表里可能已全是内容（内存缓存命中）：主动判一次，否则要等下一次状态翻转。
        scope.launch {
            delay(50)
            evaluateClear()
        }
    }

    /** 冷启动：起点取进程启动时刻（点图标起算）。 */
    fun armColdStart() {
        armStart("cold_start", processStartUptimeMs)
    }

    /** 热启动（后台切回）与返回首页共用一个入口，由 [firstMainResume]/[viewerWasOpened] 分流。 */
    fun onMainResume() {
        if (BuildConfigHolder.chroma) {
            if (firstMainResume) {
                firstMainResume = false
                lastResumeTag = "cold_start"
                armColdStart()
                return
            }
            if (viewerWasOpened) {
                viewerWasOpened = false
                lastResumeTag = "back_home"
                armStart("back_home", now())
            } else {
                lastResumeTag = "warm_resume"
                armStart("warm_resume", now())
            }
        }
    }

    /** 当前入场采样标签的只读视图（供 AlbumManagerImpl.setAlbumsData 打点用）。 */
    val currentEnterTag: String
        get() = enterTag

    /**
     * 最近一次 resume 的分类标签，供 AlbumsScreen 的入场采样打点（冷/热/返回首页）。
     *
     * 必须记**已发生过**的那一次：onMainResume 会先消费掉 firstMainResume/viewerWasOpened，
     * 等 AlbumsScreen 的 LaunchedEffect 再来读时已翻篇（曾因此把冷启动标成 warm_resume）。
     */
    val mainResumeTag: String
        get() = lastResumeTag

    /** 大图页被拉起：记下"返回首页"的判据。 */
    fun onViewerStart() {
        viewerWasOpened = true
        viewerT0Ms = now()
        viewerSharpDone = false
        log("ev=viewer_open t0=$viewerT0Ms")
    }

    /**
     * 大图页第一帧非红内容上屏。
     *
     * @param path 内容来源：placeholder（系统缩略图）/ preview（小档预览）/ standard（标准图）
     */
    fun onViewerFirstContent(path: String) {
        if (viewerT0Ms <= 0L) return
        log("ev=red_gone ms=${now() - viewerT0Ms} path=$path")
    }

    /**
     * 大图页分段耗时（相对 viewerT0），用于定位"点击→首帧"的时间花在哪一段。
     * 只在 CHROMA 变体调用，正式包零开销。
     */
    fun onViewerStage(stage: String) {
        if (viewerT0Ms <= 0L) return
        log("ev=viewer_stage stage=$stage ms=${now() - viewerT0Ms}")
    }

    /** 大图页清晰图完全显示。 */
    fun onViewerSharp(path: String) {
        if (viewerT0Ms <= 0L) return
        // ViewPager2 会预绑相邻页、preview 之后再上 highres——每次打开只认
        // 第一次"清晰图上屏"，晚到的升级/邻页回调不再覆盖事件（否则宿主
        // get:viewer_sharp 会取到被覆盖后的大值，P90 被离群值顶爆）。
        if (viewerSharpDone) return
        viewerSharpDone = true
        log("ev=viewer_sharp ms=${now() - viewerT0Ms} path=$path")
    }

    // ------------------------------------------------------------------
    // 场景四：首页相册卡"入场期"逐帧采样
    // ------------------------------------------------------------------

    private val enterSamples = ArrayList<String>()
    private var enterT0 = 0L
    private var enterLastChangeMs = 0L
    private var enterWatchStarted = false
    /** 本次入场采样的标签（cold_start / warm_resume / back_home），随事件带出。 */
    private var enterTag = "cold_start"

    /** 首页首帧起开始采样（由 AlbumsScreen 在首次组合时调用一次）。 */
    fun beginAlbumsEnter(tag: String = "cold_start") {
        if (enterT0 > 0L) return
        enterTag = tag
        enterT0 = processStartUptimeMs
        enterLastChangeMs = now()
        enterSamples.clear()
        log("ev=albums_enter_begin tag=$tag")
        if (enterWatchStarted) return
        enterWatchStarted = true
        // 静置判定必须由独立循环做：snapshotFlow 只在值变化时发射，
        // 列表一旦稳定就再也不回调，靠 collect 自己等不到"若干帧一致"。
        scope.launch {
            while (true) {
                delay(60)
                if (enterT0 <= 0L) continue
                if (enterSamples.isEmpty()) continue
                if (now() - enterLastChangeMs < 120) continue
                finishAlbumsEnter()
            }
        }
    }

    /**
     * 每帧回传当前**可见卡片**的 (id, top) 列表，由探针判定"入场期"何时结束。
     *
     * 用于区分两种观感问题：
     * - 卡片**新增**（数量随时间增长）= 数据分批到达，卡片"陆续冒出来"；
     * - 卡片**位移**（同 id 的 top 变化）= 列表被重排/插入顶掉位置。
     * 两者在用户眼里都是"元素还在组装"，但修复方向完全不同。
     *
     * 判定收敛：连续 6 帧（约 100ms）的快照完全一致即视为入场结束，
     * 打 `ev=albums_enter_end ms= frames= added= moved= max_shift=`。
     */
    fun sampleAlbumsEnter(visible: List<Pair<String, Int>>) {
        if (enterT0 <= 0L) return
        val sig = visible.joinToString(";") { "${it.first}@${it.second}" }
        if (enterSamples.lastOrNull() == sig) return
        enterSamples.add(sig)
        enterLastChangeMs = now()
    }

    /** 列表已静置 ≥120ms：比对首末快照，输出入场期总时长、新增/位移卡片数。 */
    private fun finishAlbumsEnter() {
        val first = parseSig(enterSamples.firstOrNull().orEmpty())
        val last = parseSig(enterSamples.lastOrNull().orEmpty())
        val added = (last.keys - first.keys).size
        var moved = 0
        var maxShift = 0
        for (id in last.keys) {
            val a = first[id] ?: continue
            val b = last[id]!!
            if (a != b) { moved++; maxShift = maxOf(maxShift, kotlin.math.abs(b - a)) }
        }
        log(
            "ev=albums_enter_end tag=$enterTag ms=${now() - enterT0} frames=${enterSamples.size}" +
                " cards=${last.size} added=$added moved=$moved max_shift=$maxShift"
        )
        enterT0 = 0L
    }

    /**
     * 相册 UI 状态写入打点（AlbumManagerImpl.setAlbumsData 每次调用都打一条）。
     *
     * 启动若只写一次 UI，冷启动窗口内应恰好 1 条 `ev=albums_ui_write`；
     * 多条 = 首帧被分批覆盖（卡片"先少后多"/"互换位置"的直接证据）。
     */
    fun onAlbumsUiWrite(
        main: List<com.example.yumoflatimagemanager.data.Album>,
        custom: List<com.example.yumoflatimagemanager.data.Album>,
        merged: List<com.example.yumoflatimagemanager.data.Album>,
        unchanged: Boolean,
        tag: String
    ) {
        // 打 id 序列（每项截 10 字符）：两次写入的差异即"哪张卡插入/换位"，不用截图也能定位。
        val sig = merged.joinToString(",") { it.id.take(10) }
        // 调用方：跳过本类与 AlbumManagerImpl，再跳过 AlbumLoadManager 自身，
        // 取真正调用 loadAlbumData 的那一层（回答"这次写入是谁触发的"）。
        val caller = Throwable().stackTrace
            .dropWhile { f ->
                f.className.contains("ChromaProbe") ||
                    f.className.contains("AlbumManagerImpl")
            }
            .dropWhile { f -> f.className.contains("AlbumLoadManager") }
            .take(3)
            .joinToString("<") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
            .ifEmpty { "?" }
        log(
            "ev=albums_ui_write tag=$tag same=$unchanged main=${main.size} custom=${custom.size}" +
                " merged=${merged.size} by=$caller ids=$sig"
        )
    }

    private fun parseSig(sig: String): Map<String, Int> {
        if (sig.isEmpty()) return emptyMap()
        return sig.split(";").mapNotNull { part ->
            val i = part.lastIndexOf('@')
            if (i <= 0) return@mapNotNull null
            val id = part.substring(0, i)
            val top = part.substring(i + 1).toIntOrNull() ?: return@mapNotNull null
            id to top
        }.toMap()
    }

    // ------------------------------------------------------------------
    // 网格注册与自滚动
    // ------------------------------------------------------------------

    /** 由各网格页在组合期注册，供 `cmd=profile` 做确定性滚动与停稳自动判定。 */
    fun registerGrid(state: LazyGridState, spanCount: Int) {
        if (gridState !== state) {
            gridState = state
            gridSpanCount = spanCount.coerceAtLeast(1)
            watchIdle(state)
        }
    }

    /**
     * 停稳自动判定：监听 isScrolling 翻转，滚动结束时自动开一条 scroll_idle 臂。
     * 这样无论滚动来自匀速 profile、惯性甩动还是真人手指，停稳后 100ms 内
     * 洋红清零的判定口径完全一致，宿主脚本不需要知道滚动是怎么发生的。
     */
    private fun watchIdle(state: LazyGridState) {
        idleWatcher?.cancel()
        idleWatcher = scope.launch {
            // 观察**滚动位置**而非 isScrollInProgress：scrollToItem 瞬跳一帧内完成，
            // true→false 合并在同一帧，snapshotFlow 观察不到跳变（实测踩过，
            // 表现为 ev=arm scroll_idle 永不发出）。位置口径对匀速 profile、
            // 惯性甩动、真人手指、瞬跳全部一致；连续 120ms 位置没动 = 停稳。
            // 静置判定必须用**独立轮询**：snapshotFlow 只在值变化时发射，滚动一旦
            // 停住就永远不再回调，"now()-lastMoveMs>=阈值"放 collect 里永远跑不到
            // （与场景四"6 帧一致判定永不触发"同款坑）。60ms 轮询一次位置签名，
            // 签名与上次一致且距上次移动 >= 120ms → 停稳，开 scroll_idle 臂。
            // collect 是永不返回的挂起点，"collect 之后再来一个 while(true)"
            // 永远执行不到（上一版就栽在这）。轮询与订阅各自独立协程：
            // 订阅只负责刷新 lastSig/lastMoveMs，轮询负责静置判定。
            var lastSig = -1L to -1
            var lastMoveMs = now()
            // armed 初始为 true：注册时页面多半是静止的，若不挡住，首帧 120ms 后
            // 就会开一条 scroll_idle 臂，把脚本要等的 cold_start clear 顶掉
            // （实测冷启动洋红清零"无样本"就是它）。只有真滚动过才解锁开臂权。
            var armed = true
            launch {
                snapshotFlow {
                    state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
                }.collect { (idx, off) ->
                    lastSig = idx.toLong() to off
                    lastMoveMs = now()
                }
            }
            launch {
                while (true) {
                    delay(60)
                    val cur = state.firstVisibleItemIndex.toLong() to state.firstVisibleItemScrollOffset
                    if (cur != lastSig) {
                        lastSig = cur
                        lastMoveMs = now()
                        armed = false
                    } else if (!armed && lastSig != -1L to -1 && now() - lastMoveMs >= IDLE_SETTLE_MS) {
                        armed = true   // 开一次臂后置位；要等位置再动过才允许开新臂
                        armStart("scroll_idle", now())
                    }
                }
            }
        }
    }

    private fun rowHeightPx(): Int {
        val state = gridState ?: return 0
        val info = state.layoutInfo
        return info.visibleItemsInfo.firstOrNull()?.size?.height ?: 0
    }

    /**
     * 中低速滚动：按行线性推进，行/秒 与持续时间由宿主指定。
     *
     * 用 [LazyGridState.scrollBy] 逐行推进而非惯性甩动，是因为这一档要的是**确定性速度**
     * （验收要求"10 行/秒"），惯性甩动的速度曲线不可控。
     */
    private fun runScrollProfile(rowsPerSec: Int, durationMs: Long) {
        val state = gridState
        if (state == null) {
            log("ev=scroll_abort reason=no_grid")
            return
        }
        scrollJob?.cancel()
        scrollJob = scope.launch {
            val rowH = rowHeightPx()
            if (rowH <= 0) {
                log("ev=scroll_abort reason=no_row_height")
                return@launch
            }
            val stepMs = (1000L / rowsPerSec.coerceAtLeast(1))
            val rows = (durationMs / stepMs).toInt().coerceAtLeast(1)
            log("ev=scroll_start rows_per_sec=$rowsPerSec rows=$rows row_h=$rowH")
            for (i in 0 until rows) {
                state.scrollBy(rowH.toFloat())
                delay(stepMs)
            }
            // 停稳：立刻开一条滚动空闲臂，下一帧起开始量"洋红清零"。
            armStart("scroll_idle", now())
            log("ev=scroll_end rows=$rows")
            // 停稳瞬间若全屏已无洋红，上面的 evaluateClear 会在 50ms 后用同一判据收口。
        }
    }

    // ------------------------------------------------------------------
    // 帧间隔采样
    // ------------------------------------------------------------------

    /**
     * 开始采样帧间隔。
     *
     * 口径是**相邻 vsync 时间戳之差**，不是单帧绘制时长取倒数——后者在有掉帧时会把
     * 一帧算成两个半帧，得出虚高的帧率（项目里已踩过一次）。
     *
     * 必须切到主线程再挂 Choreographer：命令入口（ContentProvider.call）跑在 Binder
     * 线程上，那个线程没有 Looper，Choreographer 回调永远不会派发（实测 n=0）。
     */
    private fun startFrameSampling() {
        if (frameSampling) return
        frameIntervalsMs.clear()
        lastFrameNanos = 0L
        frameSampling = true
        scope.launch(Dispatchers.Main) {
            if (!frameSampling) return@launch   // 停止命令已先到（切线程窗口）
            val cb = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (!frameSampling) return
                    if (lastFrameNanos > 0L) {
                        frameIntervalsMs.add((frameTimeNanos - lastFrameNanos) / 1_000_000L)
                    }
                    lastFrameNanos = frameTimeNanos
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
            frameCallback = cb
            Choreographer.getInstance().postFrameCallback(cb)
            log("ev=frames_start")
        }
    }

    private fun stopFrameSampling() {
        if (!frameSampling) return
        frameSampling = false
        // 同样切主线程摘回调（Binder 线程操作 Choreographer 不可靠），完成后统一出报告。
        scope.launch(Dispatchers.Main) {
            frameCallback?.let { runCatching { Choreographer.getInstance().removeFrameCallback(it) } }
            frameCallback = null
            // 时间序与排序序都要：百分位/极值要排序后的，连续卡死必须按**真实先后**看
            //（排序后相邻两个慢帧可能在实际时间里隔了好几秒，会把卡死统计放大）。
            val inOrder = frameIntervalsMs.filter { it > 0L }
            val samples = inOrder.sorted()
            if (samples.isEmpty()) {
                log("ev=frames n=0")
                return@launch
            }
            fun pct(p: Double): Long =
                samples[((samples.size - 1) * p).toInt().coerceIn(0, samples.size - 1)]
            val p50 = pct(0.50)
            val p90 = pct(0.90)
            // 帧间隔百分位与帧率是**倒数关系**：间隔的 P90 对应帧率的 P10，反之亦然。
            // "最低帧率"取 P95 间隔换算，**不用最大间隔**：画面静止时系统不产生新帧，
            // Choreographer 也不回调，静止空档会以几百毫秒的"间隔"混进来，
            // 直接换算成 1~2fps 的假极值（实测踩过）。P95 天然剔除这类离群空档，
            // 又仍能反映真实掉到 40fps 以下的持续慢帧。
            val p95Interval = samples[((samples.size - 1) * 0.95).toInt().coerceIn(0, samples.size - 1)]
            fun fps(intervalMs: Long): String =
                if (intervalMs <= 0L) "inf" else String.format("%.1f", 1000.0 / intervalMs)
            // 连续卡死 = 相邻两帧间隔都超过 50ms（单次慢帧以下一个快帧收尾不算卡死）。
            // 滑动窗口跑一遍即可，扫描量级 = 帧数（几百），主线程里可忽略。
            // 连续卡死 = 连续出现"慢帧"（间隔 > 50ms），且这些慢帧之间没有静止空档。
            // 间隔 > 200ms 视为"画面静止期"（无新帧可掉），既不算卡死、也把连续计数打断。
            val IDLE_GAP_MS = 200L
            var maxStall = 0
            var run = 0
            for (i in 1 until inOrder.size) {
                val v = inOrder[i]
                if (v > IDLE_GAP_MS) { run = 0; continue }   // 静止空档：断开连续
                if (v > 50L) run++ else run = 0
                if (run > maxStall) maxStall = run
            }
            // 慢帧明细（按真实先后，最多 8 条）：定位"掉帧发生在哪一段"用。
            // 只有值和时间点，不带任何业务信息，正式包不编译。
            val slow = inOrder.withIndex()
                .filter { it.value > 50L }
                .take(8)
                .joinToString(",") { "${it.index}:${it.value}" }
            log(
                "ev=frames n=${samples.size} p50_ms=$p50 p90_ms=$p90 min_ms=${samples.first()} " +
                    "fps_p50=${fps(p50)} fps_min=${fps(p95Interval)} max_ms=${samples.last()} " +
                    "stall=$maxStall slow=[$slow]"
            )
        }
    }

    // ------------------------------------------------------------------
    // 缓存清理
    // ------------------------------------------------------------------

    /**
     * 清空可重建的图片缓存，用于"清缓存后首次加载"这一档。
     *
     * 只动 App 自己的缓存目录（cacheDir 下）与内存 LRU，**不碰** MediaStore、原图或相册数据。
     */
    private fun clearCaches() {
        val ctx = AppApplication.appContext
        var dirs = 0
        var lrus = 0
        runCatching {
            coil.Coil.imageLoader(ctx).memoryCache?.clear()
        }
        runCatching {
            val mem = coil.Coil.imageLoader(ctx).memoryCache
            if (mem != null) lrus++
        }
        listOf("image_cache", "video_thumbnails").forEach { name ->
            val dir = File(ctx.cacheDir, name)
            if (dir.exists()) {
                dir.walkBottomUp().forEach { f -> runCatching { f.delete() } }
                dirs++
            }
        }
        runCatching {
            com.example.yumoflatimagemanager.ui.components.clearChromaImageCaches()
            lrus += 4
        }
        log("ev=cache_cleared dirs=$dirs lrus=$lrus")
    }

    // ------------------------------------------------------------------
    // 命令入口（由 chroma 源集的接收器调用）
    // ------------------------------------------------------------------

    fun onCommand(
        cmd: String,
        rows: Int,
        durationMs: Long,
        count: Int,
        tag: String,
    ) {
        log("ev=cmd cmd=$cmd")
        when (cmd) {
            "frames_start" -> startFrameSampling()
            "frames_stop" -> stopFrameSampling()
            "profile" -> runScrollProfile(rows, durationMs)
            "clear_cache" -> clearCaches()
            "arm" -> armStart(tag.ifEmpty { "manual" }, now())
            "tap" -> reportTapTarget()
            // 当前洋红格数快照（进入某相册后"封面是否还有未加载占位"的直接取证）：
            // 只读内存态，不触碰任何图片文件。
            "magenta" -> log("ev=magenta n=${magentaCellCount()} cells=${liveCells.size}")
            "generate" -> {
                scope.launch(Dispatchers.IO) {
                    val n = if (count > 0) count else 500
                    val name = DebugAlbumGenerator.generate(AppApplication.appContext, "ChromaTest", n)
                    log("ev=gen n=$n bucket=$name done")
                }
            }
            "reset" -> {
                lastMagentaCount = -1
                liveCells.clear()
                cellBounds.clear()
                blurAtMs.clear()
                firstSeenLogged.clear()
                magentaSinceMs.clear()
                arm = null
                hadMagentaInArm = false
                clearRecordedForArm = false
                log("ev=reset")
            }
            else -> log("ev=cmd_unknown cmd=$cmd")
        }
    }

    /**
     * 把候选格中心报给宿主脚本，由脚本发 `input tap`。
     *
     * 必须报**全部**候选而不是随机一个：LazyGrid 会预取视口下方一两行的格子并触发
     * onGloballyPositioned，这些格的中心在屏幕外或压在系统手势区，盲点会点空。
     * 脚本按屏幕安全区过滤后随机取，点完再校验前台确实进了大图。
     */
    private fun reportTapTarget() {
        val candidates = cellBounds.values.toList()
        if (candidates.isEmpty()) {
            log("ev=tap_target none")
            return
        }
        val pts = candidates.joinToString(";") { r ->
            "${(r[0] + r[2]) / 2},${(r[1] + r[3]) / 2}"
        }
        val r = candidates.random()
        log("ev=tap_target x=${(r[0] + r[2]) / 2} y=${(r[1] + r[3]) / 2} of=${candidates.size}")
        log("ev=tap_candidates n=${candidates.size} pts=$pts")
    }

    /** 进程内查询：当前是否处于洋红未加载态（供脚本二次校验）。 */
    fun magentaCellCount(): Int = liveCells.values.count { it.magenta }

    /**
     * 屏内可见的洋红格数：以 LazyGrid **布局层的可见列表**为准。
     *
     * liveCells 里混着滚出屏但组合尚未销毁的格子（onCellGone 滞后）；曾经想靠
     * bBounds 与窗口相交过滤，但瞬跳后离屏格子的 last bounds 停在滚动前的位置，
     * 依旧被判成"屏内"，实测峰值 96 > 屏容 40 的假象。layoutInfo.visibleItemsInfo
     * 是布局阶段给出的权威可见集合，且其 item key 与探针 key 同为 uri 字符串。
     */
    private fun visibleMagentaCount(): Int {
        val state = gridState
        val keys: Set<String>? = state?.layoutInfo?.visibleItemsInfo
            ?.mapNotNull { keyText(it.key) }?.toSet()
        if (keys.isNullOrEmpty()) {
            // 没有注册网格（如大图页）时退回全表计数。
            return magentaCellCount()
        }
        var n = 0
        for (k in keys) {
            if (liveCells[k]?.magenta == true) n++
        }
        return n
    }

    /** 屏内可见的洋红格 key 列表（取证用，仅小 n 时调用）。 */
    private fun visibleMagentaKeys(): List<String> {
        val keys = gridState?.layoutInfo?.visibleItemsInfo
            ?.mapNotNull { keyText(it.key) }?.toSet() ?: return emptyList()
        return keys.filter { liveCells[it]?.magenta == true }
    }

    private fun keyText(key: Any?): String? = key?.toString()

    /**
     * 编译期开关的间接读取。
     *
     * 单独包一层是为了让所有探针入口只依赖一处常量，便于日后整体摘除；
     * 非 chroma 变体里这个值是 false，Kotlin 会把 `if (false)` 的分支整段编掉。
     */
    private object BuildConfigHolder {
        val chroma: Boolean = com.example.yumoflatimagemanager.BuildConfig.CHROMA
    }
}
