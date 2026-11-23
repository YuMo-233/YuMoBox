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
