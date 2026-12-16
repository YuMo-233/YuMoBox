package com.example.yumoflatimagemanager.data

/**
 * 多选底部菜单 DIY 排序的**纯逻辑**（无 Android 依赖，可 JVM 单测）。
 *
 * 数据模型：每个页面（相册列表 / 相册详情）一份 [MenuLayout]，
 * 由「外层区（主栏，最多 [MAX_OUTER] 项）」+「抽屉区（更多面板）」两段组成。
 * 两段各自保持用户拖拽后的顺序；渲染时两区互不干扰。
 *
 * 持久化格式（见 [MenuOrderRepository]）：`外层id,外层id…|抽屉id,抽屉id…`
 * 用 `|` 分隔两区，`,` 分隔区内项。id 只含 ASCII，不含 `,` `|`。
 */
object MenuOrderLogic {

    /** 外层主栏最多容纳的自定义项数（不含焊死的「更多」）。 */
    const val MAX_OUTER = 4

    /** 抽屉列数（每行 4 个）。 */
    const val DRAWER_COLUMNS = 4

    // ── 稳定 id（持久化键，勿用中文 label：label 会随场景变）──
    // ALBUM_LIST 外层
    const val ID_DELETE = "delete"
    const val ID_ALBUM_EDIT = "album_edit" // 分类相册=编辑相册，普通相册=重命名（同一个槽位）
    const val ID_PRIVACY = "privacy"
    // ALBUM_LIST 抽屉
    const val ID_CLOUD = "cloud"
    const val ID_PIN = "pin"
    const val ID_RELEASE_SPACE = "release"
    // ALBUM_DETAIL 外层
    const val ID_ADD_TO = "add_to"
    const val ID_TAG = "tag"
    // ALBUM_DETAIL 抽屉
    const val ID_DOWNLOAD = "download"
    const val ID_SHARE = "share"
    const val ID_WATERMARK = "watermark"
    const val ID_TEMP_SHOW = "temp_show"
    const val ID_SET_TIME = "set_time"

    /**
     * 某页面菜单的两个区块（顺序即用户拖拽后的顺序）。
     * 约束：[outer] 最多 [MAX_OUTER] 项，其余都在 [drawer]。
     */
    data class MenuLayout(
        val outer: List<String>,
        val drawer: List<String>,
    ) {
        fun allIds(): List<String> = outer + drawer
    }

    /** 页面默认布局 = 现状（改造前硬编码的按钮组合与顺序）。 */
    fun defaultLayout(pageKey: String): MenuLayout = when (pageKey) {
        PrefKeys.MENU_ORDER_ALBUM_DETAIL -> MenuLayout(
            outer = listOf(ID_ADD_TO, ID_DELETE, ID_TAG),
            drawer = listOf(
                ID_DOWNLOAD, ID_RELEASE_SPACE, ID_SHARE,
                ID_WATERMARK, ID_TEMP_SHOW, ID_SET_TIME,
            ),
        )
        else -> MenuLayout( // 默认按 ALBUM_LIST 处理
            outer = listOf(ID_DELETE, ID_ALBUM_EDIT, ID_PRIVACY),
            drawer = listOf(ID_CLOUD, ID_PIN, ID_RELEASE_SPACE),
        )
    }

    /**
     * 解析持久化串并与默认布局合并，保证：
     * 1) 结果只含该页「已知 id」，未知 id 丢弃；
     * 2) 每个已知 id 恰好出现一次（重复只留首个）；
     * 3) 持久化里缺失的已知 id 按其**默认所在区块**补回该区块**末尾**；
     * 4) 外层超 [MAX_OUTER] 的溢出项顺移到抽屉区**最前**（保持相对顺序）。
     * 任何异常输入（空/乱码）都退回默认布局，不抛。
     */
    fun parse(persisted: String?, defaults: MenuLayout): MenuLayout {
        if (persisted.isNullOrBlank()) return defaults
        val known = defaults.allIds().toSet()
        val sections = persisted.split('|', limit = 2)
        val rawOuter = (sections.getOrNull(0) ?: "").split(',').map { it.trim() }
        val rawDrawer = (sections.getOrNull(1) ?: "").split(',').map { it.trim() }

        val seen = LinkedHashSet<String>()
        val outer = ArrayList<String>()
        val drawer = ArrayList<String>()
        for (id in rawOuter) if (id in known && seen.add(id)) outer.add(id)
        for (id in rawDrawer) if (id in known && seen.add(id)) drawer.add(id)

        // 补回缺失的已知 id：按默认区块归属，追加到该区块末尾
        for (id in defaults.outer) if (seen.add(id)) outer.add(id)
        for (id in defaults.drawer) if (seen.add(id)) drawer.add(id)

        // 外层封顶：溢出顺移到抽屉区最前
        if (outer.size > MAX_OUTER) {
            val overflow = outer.subList(MAX_OUTER, outer.size).toList()
            while (outer.size > MAX_OUTER) outer.removeAt(outer.size - 1)
            drawer.addAll(0, overflow)
        }
        return MenuLayout(outer, drawer)
    }

    /** 序列化为持久化串。 */
    fun serialize(layout: MenuLayout): String =
        layout.outer.joinToString(",") + "|" + layout.drawer.joinToString(",")

    /**
     * 拖拽编辑态用的**单一扁平列表**里，把「更多」分隔位也算进去的完整顺序：
     * 返回 `outer + [MORE] + drawer`（外层在前，更多居中，抽屉在后）。
     * 编辑面板把它一次性铺平渲染，用户可把任意项拖过分隔位实现「内外互换」。
     */
    const val MORE_SENTINEL = "__more__"

    fun flattenForEdit(layout: MenuLayout): List<String> =
        layout.outer + MORE_SENTINEL + layout.drawer

    /** 视觉分区：底行（外层项 + 焊死的「更多」）。 */
    const val REGION_OUTER = 0

    /** 视觉分区：展开的抽屉段。 */
    const val REGION_DRAWER = 1

    /**
     * 某一项在某个顺序下的**视觉槽位** =（分区, 区内位次），位次只数该分区内**可见**的项。
     *
     * 为什么不能直接用扁平下标：隔着「更多」的分区边界，扁平下标加 1 在视觉上可能一格都没动
     * （例如外层插入一项时，抽屉项扁平下标整体 +1、屏幕上位置不变）。用它做让位预演，会让
     * 整段抽屉项一起向右挪一格、叠在右邻居身上（实测「编辑标签」叠成重影）。
     * 视觉槽位是「屏幕上的第几个坑」，同一槽位键在前后两个顺序里指向同一个位置。
     */
    fun visualSlot(flat: List<String>, id: String, isVisible: (String) -> Boolean): Pair<Int, Int>? {
        val idx = flat.indexOf(id)
        if (idx < 0) return null
        val moreIndex = flat.indexOf(MORE_SENTINEL)
        val region = if (moreIndex >= 0 && idx > moreIndex) REGION_DRAWER else REGION_OUTER
        val from = if (region == REGION_OUTER) 0 else moreIndex + 1
        var ordinal = 0
        for (i in from until idx) {
            val cellId = flat[i]
            if (cellId != MORE_SENTINEL && isVisible(cellId)) ordinal++
        }
        return region to ordinal
    }

    /** [visualSlot] 的逆查询：某个视觉槽位当前由哪个可见项占着（空槽返回 null）。 */
    fun occupantAtVisualSlot(
        flat: List<String>,
        region: Int,
        ordinal: Int,
        isVisible: (String) -> Boolean,
    ): String? {
        val moreIndex = flat.indexOf(MORE_SENTINEL)
        val from = if (region == REGION_OUTER) 0 else moreIndex + 1
        val to = if (region == REGION_OUTER) {
            if (moreIndex >= 0) moreIndex else flat.size
        } else {
            flat.size
        }
        var n = 0
        for (i in from until to) {
            val cellId = flat[i]
            if (cellId == MORE_SENTINEL || !isVisible(cellId)) continue
            if (n == ordinal) return cellId
            n++
        }
        return null
    }

    /**
     * 由编辑态扁平顺序（含 [MORE_SENTINEL]）反推两区块布局。
     * 规则：分隔位之前=外层（最多 [MAX_OUTER]，多的顺移到抽屉最前），之后=抽屉。
     */
    fun fromFlattened(flat: List<String>): MenuLayout {
        val idx = flat.indexOf(MORE_SENTINEL)
        val (before, after) = if (idx < 0) {
            flat to emptyList()
        } else {
            flat.subList(0, idx) to flat.subList(idx + 1, flat.size)
        }
        val outer = before.toMutableList()
        val drawer = after.toMutableList()
        if (outer.size > MAX_OUTER) {
            val overflow = outer.subList(MAX_OUTER, outer.size).toList()
            while (outer.size > MAX_OUTER) outer.removeAt(outer.size - 1)
            drawer.addAll(0, overflow)
        }
        return MenuLayout(outer, drawer)
    }

    /**
     * 把「更多」的索引夹紧到 [0, [MAX_OUTER]]：它左边最多 [MAX_OUTER] 项（底层栏上限），
     * 多出来的顺移进抽屉区。拖动时实时夹紧，避免外层超额。
     */
    fun clampSentinel(flat: List<String>): List<String> {
        val index = flat.indexOf(MORE_SENTINEL)
        if (index < 0 || index <= MAX_OUTER) return flat
        val mutable = flat.toMutableList()
        mutable.removeAt(index)
        mutable.add(MAX_OUTER, MORE_SENTINEL)
        return mutable
    }

    /**
     * 拖拽松手时的**单次落位**：把 `flat[from]`（真实扁平下标，含「更多」哨兵）搬到 `flat[to]`，
     * 跨「更多」时允许外层临时多 1 项，搬完再 [clampSentinel] 把外层截回到最多 [MAX_OUTER] 项。
     *
     * 拖拽期间不再逐帧改列表（否则布局反复重排、被避免的元素闪烁，且多步拖动会因几何错位
     * 拖不回来）；所有换位收敛到松手这一次。返回 [DropResult.overflowed] 表示本次落位把某项
     * 挤进了抽屉（外层满 4 被挤出），供上层弹一次「已移入更多」。
     *
     * 不可拖项（「更多」哨兵）或非法下标：原样返回、`overflowed=false`。
     */
    data class DropResult(val flat: List<String>, val overflowed: Boolean)

    /**
     * 拖到**底行**时的落位下标。[insertSlot] 是扁平表里的「插入前空隙」下标：`k` 表示
     * 「放在扁平表第 k 项之前」，取值 0..「更多」的扁平下标（等于后者 = 追加到外层末尾）。
     *
     * 为什么需要这条：外层被拖空后，底行只剩锁死的「更多」——它不进落点候选，于是
     * `resolveDropTarget` 退化到欧氏最近，永远命中上方的抽屉格，**抽屉项再也拖不回常规菜单**
     * （Bug 2 的根因）。底行是焊死的可见目标区，用「插入位」直接表达，不依赖任何可拖格命中。
     *
     * 返回的 `to` 是 [moveMutable] 口径（先删后插）的下标，处理两处特有语义：
     * - 拖的是外层项（from 在「更多」左侧）：删自身会让后面左移一格，故 insertSlot > from 时先减 1；
     * - 拖的是抽屉项且**外层已满**：末尾追加会被 [clampSentinel] 立刻挤回抽屉（白拖），
     *   改为占据最后一个槽位，让原最后一项被顺移进抽屉。
     *
     * 返回 null 表示无需移动（下标非法 / 拖的是「更多」本身 / 它已在目标位）。
     */
    fun outerDropTarget(flat: List<String>, from: Int, insertSlot: Int): Int? {
        if (from !in flat.indices) return null
        if (flat[from] == MORE_SENTINEL) return null
        val moreIndex = flat.indexOf(MORE_SENTINEL)
        if (moreIndex < 0) return null
        if (from < moreIndex) {
            val to = if (insertSlot > from) insertSlot - 1 else insertSlot
            val clamped = to.coerceIn(0, (moreIndex - 1).coerceAtLeast(0))
            return if (clamped == from) null else clamped
        }
        // 来自抽屉：外层空位数 = moreIndex；只有还有空位才能追加，否则占最后槽位。
        val to = if (moreIndex < MAX_OUTER) {
            insertSlot.coerceIn(0, moreIndex)
        } else {
            insertSlot.coerceIn(0, MAX_OUTER - 1)
        }
        return if (to == from) null else to
    }

    fun reorderOnDrop(flat: List<String>, from: Int, to: Int): DropResult {
        if (from == to || from !in flat.indices || to !in flat.indices) return DropResult(flat, false)
        if (flat[from] == MORE_SENTINEL) return DropResult(flat, false)
        val mutable = flat.toMutableList()
        if (!moveMutable(mutable, from, to)) return DropResult(flat, false)
        // 搬完若「更多」左侧超过 MAX_OUTER，说明外层塞不下、有项被顺移进抽屉 → 溢出提示。
        val overflowed = mutable.indexOf(MORE_SENTINEL) > MAX_OUTER
        return DropResult(clampSentinel(mutable), overflowed)
    }

    /**
     * 原生拖拽回调里把 `from→to` 搬到列表上（就地更新）。
     * 这是 sh.calvin.reorderable 的标准 onMove 语义：先取被拖项，再删除，再插到目标位。
     * 返回是否发生了有效移动（越界/同位置 → false，调用方可跳过 recomposition）。
     */
    fun moveMutable(list: MutableList<String>, from: Int, to: Int): Boolean {
        if (from == to) return false
        if (from !in list.indices || to !in list.indices) return false
        val item = list.removeAt(from)
        list.add(to, item)
        return true
    }
}
