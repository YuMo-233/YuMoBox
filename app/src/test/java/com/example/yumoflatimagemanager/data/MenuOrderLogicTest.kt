package com.example.yumoflatimagemanager.data

import com.example.yumoflatimagemanager.data.MenuOrderLogic.MORE_SENTINEL
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 菜单 DIY 排序纯逻辑测试（JVM，无 Robolectric）。
 *
 * 这批覆盖的是「持久化串 ↔ 两区块布局 ↔ 编辑态扁平表」的往返与边界：
 * 顺序读错是静默错（界面按钮顺序乱了用户未必立刻察觉，但拖拽重排会莫名错位）。
 * 边界重点：缺项补默认、重复去重、未知 id 丢弃、外层超 4 溢出顺移、脏串回退。
 */
class MenuOrderLogicTest {

    private val listDefault = MenuOrderLogic.defaultLayout(PrefKeys.MENU_ORDER_ALBUM_LIST)
    private val detailDefault = MenuOrderLogic.defaultLayout(PrefKeys.MENU_ORDER_ALBUM_DETAIL)

    // ==================== 默认 = 现状 ====================

    @Test
    fun `默认布局等于改造前现状_相册列表`() {
        assertThat(listDefault.outer)
            .containsExactly("delete", "album_edit", "privacy").inOrder()
        assertThat(listDefault.drawer)
            .containsExactly("cloud", "pin", "release").inOrder()
    }

    @Test
    fun `默认布局等于改造前现状_相册详情`() {
        assertThat(detailDefault.outer)
            .containsExactly("add_to", "delete", "tag").inOrder()
        assertThat(detailDefault.drawer)
            .containsExactly("download", "release", "share", "watermark", "temp_show", "set_time")
            .inOrder()
    }

    // ==================== parse 兜底 ====================

    @Test
    fun `空串退回默认`() {
        assertThat(MenuOrderLogic.parse(null, listDefault)).isEqualTo(listDefault)
        assertThat(MenuOrderLogic.parse("", listDefault)).isEqualTo(listDefault)
        assertThat(MenuOrderLogic.parse("   ", listDefault)).isEqualTo(listDefault)
    }

    @Test
    fun `脏串异常字符退回默认_已知id全缺失则补全默认`() {
        // 完全没有已知 id，等价于什么都没存 → 应补全为默认
        val parsed = MenuOrderLogic.parse("garbage|@@@", listDefault)
        assertThat(parsed).isEqualTo(listDefault)
    }

    @Test
    fun `未知id被丢弃_已知id保留`() {
        val parsed = MenuOrderLogic.parse("delete,unknow,album_edit|ghost,cloud", listDefault)
        // unknow 丢弃；delete/album_edit 保留原序；privacy 默认在外层、未在持久化出现 → 补到外层末尾
        assertThat(parsed.outer).containsExactly("delete", "album_edit", "privacy").inOrder()
        assertThat(parsed.outer.last()).isEqualTo("privacy")
        // pin/release 默认在抽屉，未出现 → 补到抽屉末尾；ghost 丢弃，cloud 保留在前
        assertThat(parsed.drawer).containsExactly("cloud", "pin", "release").inOrder()
        assertThat(parsed.allIds()).doesNotContain("unknow")
        assertThat(parsed.allIds()).doesNotContain("ghost")
    }

    @Test
    fun `重复id只保留首个`() {
        val parsed = MenuOrderLogic.parse("delete,delete,album_edit,privacy|cloud,cloud", listDefault)
        assertThat(parsed.allIds().count { it == "delete" }).isEqualTo(1)
        assertThat(parsed.allIds().count { it == "cloud" }).isEqualTo(1)
    }

    // ==================== 外层封顶溢出 ====================

    @Test
    fun `外层超过4_溢出顺移到抽屉最前`() {
        // 详情页已知 id 共 9 个全塞外层
        val all = detailDefault.allIds().joinToString(",")
        val parsed = MenuOrderLogic.parse("$all|", detailDefault)
        assertThat(parsed.outer).hasSize(MenuOrderLogic.MAX_OUTER)
        assertThat(parsed.outer).containsExactly("add_to", "delete", "tag", "download").inOrder()
        // 溢出的 release/share/... 顺移到抽屉最前
        assertThat(parsed.drawer.first()).isEqualTo("release")
        assertThat(parsed.allIds()).containsExactlyElementsIn(detailDefault.allIds())
    }

    // ==================== 序列化往返 ====================

    @Test
    fun `序列化再解析_稳定不变`() {
        val custom = MenuOrderLogic.MenuLayout(
            outer = listOf("privacy", "album_edit", "delete"),
            drawer = listOf("release", "pin", "cloud"),
        )
        val round = MenuOrderLogic.parse(MenuOrderLogic.serialize(custom), listDefault)
        assertThat(round).isEqualTo(custom)
    }

    // ==================== 编辑态扁平表 ====================

    @Test
    fun `扁平表_外层_分隔位_抽屉 的顺序`() {
        val flat = MenuOrderLogic.flattenForEdit(listDefault)
        assertThat(flat).containsExactly(
            "delete", "album_edit", "privacy",
            MORE_SENTINEL,
            "cloud", "pin", "release",
        ).inOrder()
    }

    @Test
    fun `由扁平表还原_项跨过分隔位即换区`() {
        // 把 cloud 拖到外层区（分隔位之前）→ 它成为外层
        val flat = listOf("delete", "cloud", "album_edit", "privacy", MORE_SENTINEL, "pin", "release")
        val layout = MenuOrderLogic.fromFlattened(flat)
        assertThat(layout.outer).containsExactly("delete", "cloud", "album_edit", "privacy").inOrder()
        assertThat(layout.drawer).containsExactly("pin", "release").inOrder()
    }

    @Test
    fun `由扁平表还原_外层超过4溢出`() {
        val flat = listOf(
            "a", "b", "c", "d", "e",
            MORE_SENTINEL,
            "f",
        )
        val layout = MenuOrderLogic.fromFlattened(flat)
        assertThat(layout.outer).hasSize(4)
        assertThat(layout.drawer).containsExactly("e", "f").inOrder()
    }

    @Test
    fun `扁平表无分隔位_全归外层并封顶`() {
        val flat = listOf("a", "b", "c", "d", "e", "f")
        val layout = MenuOrderLogic.fromFlattened(flat)
        assertThat(layout.outer).hasSize(4)
        assertThat(layout.drawer).containsExactly("e", "f").inOrder()
    }

    // ==================== 拖拽 onMove ====================

    @Test
    fun `moveMutable_正常移动`() {
        val list = mutableListOf("a", "b", "c", "d")
        assertThat(MenuOrderLogic.moveMutable(list, 0, 2)).isTrue()
        assertThat(list).containsExactly("b", "c", "a", "d").inOrder()
    }

    // ==================== 「更多」夹紧 ====================

    @Test
    fun `clampSentinel_MORE超界被夹回第4位_原第4第5项顺移到第5第6位`() {
        val flat = listOf("a", "b", "c", "d", "e", "f", MORE_SENTINEL, "g", "h")
        val clamped = MenuOrderLogic.clampSentinel(flat)
        assertThat(clamped).containsExactly(
            "a", "b", "c", "d", MORE_SENTINEL, "e", "f", "g", "h",
        ).inOrder()
        // 原 index 4/5 的 e/f 顺移到 5/6，相对次序不变
        assertThat(clamped.indexOf("e")).isEqualTo(5)
        assertThat(clamped.indexOf("f")).isEqualTo(6)
    }

    @Test
    fun `clampSentinel_MORE恰在MAX_OUTER不动`() {
        val flat = listOf("a", "b", "c", "d", MORE_SENTINEL, "e")
        val clamped = MenuOrderLogic.clampSentinel(flat)
        assertThat(clamped).containsExactly("a", "b", "c", "d", MORE_SENTINEL, "e").inOrder()
    }

    @Test
    fun `clampSentinel_无MORE原样返回`() {
        val flat = listOf("a", "b", "c", "d", "e", "f")
        val clamped = MenuOrderLogic.clampSentinel(flat)
        assertThat(clamped).containsExactly("a", "b", "c", "d", "e", "f").inOrder()
    }

    // ==================== reorderOnDrop / outerDropTarget ====================

    @Test
    fun `reorderOnDrop_普通换位无溢出`() {
        val flat = listOf("a", "b", "c", "d", MORE_SENTINEL, "e", "f")
        val r = MenuOrderLogic.reorderOnDrop(flat, 0, 2)
        assertThat(r.flat).containsExactly("b", "c", "a", "d", MORE_SENTINEL, "e", "f").inOrder()
        assertThat(r.overflowed).isFalse()
    }

    @Test
    fun `reorderOnDrop_外层内换位`() {
        // from=1 到 to=0（外层内部互换）
        val flat = listOf("a", "b", "c", "d", MORE_SENTINEL, "e", "f")
        val r = MenuOrderLogic.reorderOnDrop(flat, 1, 0)
        assertThat(r.flat).containsExactly("b", "a", "c", "d", MORE_SENTINEL, "e", "f").inOrder()
        assertThat(r.overflowed).isFalse()
    }

    @Test
    fun `reorderOnDrop_抽屉拖回外层有空位`() {
        // from=6 (f) 到 to=3 (MORE 前最后一位)，外层只有 3 项 < MAX_OUTER
        val flat = listOf("a", "b", "c", MORE_SENTINEL, "d", "e", "f")
        val r = MenuOrderLogic.reorderOnDrop(flat, 6, 3)
        assertThat(r.flat).containsExactly("a", "b", "c", "f", MORE_SENTINEL, "d", "e").inOrder()
        assertThat(r.overflowed).isFalse()
    }

    @Test
    fun `reorderOnDrop_抽屉拖回外层已满_溢出并顺移一项`() {
        // 外层已满 4 项，抽屉项拖到外层第 2 位 → 原第 4 项被挤入抽屉
        val flat = listOf("a", "b", "c", "d", MORE_SENTINEL, "e", "f")
        val r = MenuOrderLogic.reorderOnDrop(flat, 6, 2)
        assertThat(r.flat).containsExactly("a", "b", "f", "c", MORE_SENTINEL, "d", "e").inOrder()
        assertThat(r.overflowed).isTrue()
    }

    @Test
    fun `reorderOnDrop_拖MORE或同位置或越界_原样返回`() {
        val flat = listOf("a", "b", "c", "d", MORE_SENTINEL, "e")
        assertThat(MenuOrderLogic.reorderOnDrop(flat, 4, 4).flat).containsExactlyElementsIn(flat).inOrder()
        assertThat(MenuOrderLogic.reorderOnDrop(flat, 0, 0).flat).containsExactlyElementsIn(flat).inOrder()
        assertThat(MenuOrderLogic.reorderOnDrop(flat, -1, 2).flat).containsExactlyElementsIn(flat).inOrder()
        assertThat(MenuOrderLogic.reorderOnDrop(flat, 0, 9).flat).containsExactlyElementsIn(flat).inOrder()
    }

    @Test
    fun `outerDropTarget_外层内部重排`() {
        val flat = listOf("a", "b", "c", "d", MORE_SENTINEL, "e", "f")
        // 外层有 4 项，插入位 0..4。把 from=1 拖到插入位 0（压在最左）
        val to = MenuOrderLogic.outerDropTarget(flat, 1, 0)
        assertThat(to).isEqualTo(0)
        // from=0 拖到插入位 2（从左往右数第 3 个空隙）
        val to2 = MenuOrderLogic.outerDropTarget(flat, 0, 2)
        assertThat(to2).isEqualTo(1) // 删自身左移 1，原插入位 2→1
    }

    @Test
    fun `outerDropTarget_外层已满_抽屉拖入占最后槽位`() {
        val flat = listOf("a", "b", "c", "d", MORE_SENTINEL, "e", "f")
        // 外层满 4，来自抽屉 (from=6)，插入位=4 (末尾追加) → 应落到 to=3 (占最后槽位)
        val to = MenuOrderLogic.outerDropTarget(flat, 6, 4)
        assertThat(to).isEqualTo(3)
        // 插入位=2（中间） → to=2
        val to2 = MenuOrderLogic.outerDropTarget(flat, 6, 2)
        assertThat(to2).isEqualTo(2)
    }

    @Test
    fun `outerDropTarget_外层空_抽屉拖入落第0位`() {
        val flat = listOf(MORE_SENTINEL, "a", "b", "c")
        val to = MenuOrderLogic.outerDropTarget(flat, 1, 0)
        assertThat(to).isEqualTo(0)
    }

    @Test
    fun `outerDropTarget_外层1项_抽屉拖入插入位0在左_1在右`() {
        val flat = listOf("a", MORE_SENTINEL, "b", "c")
        // 插入位 0 → 压在 a 左侧 → to=0
        val to0 = MenuOrderLogic.outerDropTarget(flat, 2, 0)
        assertThat(to0).isEqualTo(0)
        // 插入位 1 → 压在 a 右侧（即 MORE 左侧） → to=1
        val to1 = MenuOrderLogic.outerDropTarget(flat, 2, 1)
        assertThat(to1).isEqualTo(1)
    }

    @Test
    fun `outerDropTarget_抽屉拖入越界插入位按外层格数夹紧`() {
        // 外层仅 2 项（未满），抽屉项拖到行末右侧 → 插入位应夹到外层末尾（=2，MORE 正左）,
        // 不能溢出到 MORE 右侧（那等于没进常规菜单）。
        val flat = listOf("a", "b", MORE_SENTINEL, "c", "d")
        val to = MenuOrderLogic.outerDropTarget(flat, 3, 5)
        assertThat(to).isEqualTo(2)
        val r = MenuOrderLogic.reorderOnDrop(flat, 3, 2)
        assertThat(r.flat).containsExactly("a", "b", "c", MORE_SENTINEL, "d").inOrder()
        assertThat(r.overflowed).isFalse()
    }

    @Test
    fun `outerDropTarget_MORE或同位置或越界from返回null_越界插入位夹紧`() {
        val flat = listOf("a", "b", "c", "d", MORE_SENTINEL, "e")
        assertThat(MenuOrderLogic.outerDropTarget(flat, 4, 0)).isNull() // 拖 MORE
        assertThat(MenuOrderLogic.outerDropTarget(flat, 0, 0)).isNull() // 已在目标位
        assertThat(MenuOrderLogic.outerDropTarget(flat, -1, 0)).isNull()
        assertThat(MenuOrderLogic.outerDropTarget(flat, 9, 0)).isNull()
        // 插入位越界按「最右空隙」夹紧（指针拖到行末右侧的合法语义）
        assertThat(MenuOrderLogic.outerDropTarget(flat, 0, 9)).isEqualTo(3)
        // 上界必须止于「更多」左侧（moreIndex-1=3）：落到 moreIndex=4 等于跳过分隔位掉进抽屉
        assertThat(MenuOrderLogic.outerDropTarget(flat, 1, 9)).isEqualTo(3)
        val r = MenuOrderLogic.reorderOnDrop(flat, 1, 3)
        assertThat(r.flat).containsExactly("a", "c", "d", "b", MORE_SENTINEL, "e").inOrder()
    }

    @Test
    fun `moveMutable_同位置或越界返回false`() {
        val list = mutableListOf("a", "b", "c")
        assertThat(MenuOrderLogic.moveMutable(list, 1, 1)).isFalse()
        assertThat(MenuOrderLogic.moveMutable(list, -1, 0)).isFalse()
        assertThat(MenuOrderLogic.moveMutable(list, 0, 9)).isFalse()
        assertThat(list).containsExactly("a", "b", "c").inOrder()
    }

    // ==================== 视觉槽位（让位预演口径，必修 M2） ====================

    private val allVisible: (String) -> Boolean = { true }

    @Test
    fun `视觉槽位_抽屉项被顶进抽屉后分区由外层变抽屉`() {
        // 外层满 4，把抽屉项 e 插到外层第 1 位 → 原最后一项 d 被顺移进抽屉最前。
        val before = listOf("a", "b", "c", "d", MORE_SENTINEL, "e", "f")
        val after = MenuOrderLogic.reorderOnDrop(before, 5, 1).flat
        assertThat(after).containsExactly("a", "e", "b", "c", MORE_SENTINEL, "d", "f").inOrder()
        // d 换区：扁平下标 3→5，视觉槽位从「外层第 3 位」变成「抽屉第 0 位」
        assertThat(MenuOrderLogic.visualSlot(before, "d", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_OUTER to 3)
        assertThat(MenuOrderLogic.visualSlot(after, "d", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_DRAWER to 0)
        // f 的视觉槽位不变（e 从抽屉被搬走、d 从外层挤进来，正好一进一出）——
        // 这正是「按视觉槽位比」的价值：屏幕上 f 确实一格没动，不该给它预移。
        assertThat(MenuOrderLogic.visualSlot(before, "f", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_DRAWER to 1)
        assertThat(MenuOrderLogic.visualSlot(after, "f", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_DRAWER to 1)
    }

    @Test
    fun `视觉槽位_不同项不会落到同一视觉槽位`() {
        // 让位预演不允许两项抢同一个坑（否则半途叠印 = M2 双影）。
        val before = listOf("a", "b", "c", "d", MORE_SENTINEL, "e", "f", "g")
        // 枚举每一个可能落点，落位后所有可见项的视觉槽位必须互不相同。
        for (from in before.indices) {
            if (before[from] == MORE_SENTINEL) continue
            for (to in before.indices) {
                val after = MenuOrderLogic.reorderOnDrop(before, from, to).flat
                val slots = after.filter { it != MORE_SENTINEL }
                    .mapNotNull { MenuOrderLogic.visualSlot(after, it, allVisible) }
                assertThat(slots).hasSize(after.size - 1)
                assertThat(slots.toSet()).hasSize(slots.size)
            }
        }
    }

    @Test
    fun `视觉槽位_外层项与抽屉项分区不同`() {
        val flat = listOf("a", "b", MORE_SENTINEL, "c", "d")
        assertThat(MenuOrderLogic.visualSlot(flat, "a", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_OUTER to 0)
        assertThat(MenuOrderLogic.visualSlot(flat, "b", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_OUTER to 1)
        assertThat(MenuOrderLogic.visualSlot(flat, "c", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_DRAWER to 0)
        assertThat(MenuOrderLogic.visualSlot(flat, "d", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_DRAWER to 1)
        // 「更多」自身不是可让位格
        assertThat(MenuOrderLogic.visualSlot(flat, MORE_SENTINEL, allVisible)).isNotNull()
        assertThat(MenuOrderLogic.visualSlot(flat, "missing", allVisible)).isNull()
    }

    @Test
    fun `视觉槽位_只数可见项_隐藏项不占坑`() {
        val flat = listOf("a", "b", "c", MORE_SENTINEL, "d")
        val hideB: (String) -> Boolean = { it != "b" }
        // b 隐藏 → c 的视觉位次从 2 变成 1
        assertThat(MenuOrderLogic.visualSlot(flat, "c", allVisible))
            .isEqualTo(MenuOrderLogic.REGION_OUTER to 2)
        assertThat(MenuOrderLogic.visualSlot(flat, "c", hideB))
            .isEqualTo(MenuOrderLogic.REGION_OUTER to 1)
    }

    @Test
    fun `视觉槽位占位者_正查反查互逆`() {
        val flat = listOf("a", "b", MORE_SENTINEL, "c", "d")
        assertThat(MenuOrderLogic.occupantAtVisualSlot(flat, MenuOrderLogic.REGION_OUTER, 1, allVisible))
            .isEqualTo("b")
        assertThat(MenuOrderLogic.occupantAtVisualSlot(flat, MenuOrderLogic.REGION_DRAWER, 0, allVisible))
            .isEqualTo("c")
        // 越界槽位 → null（空槽）
        assertThat(MenuOrderLogic.occupantAtVisualSlot(flat, MenuOrderLogic.REGION_OUTER, 5, allVisible))
            .isNull()
        // 外层位次超过外层实际格数时也必须是 null——不能顺着越过「更多」去拿抽屉项占位。
        // （外层只有 a,b 两格，位次 2 在外层不存在；抽屉里的 c 不得顶上来。）
        assertThat(MenuOrderLogic.occupantAtVisualSlot(flat, MenuOrderLogic.REGION_OUTER, 2, allVisible))
            .isNull()
        // 隐藏项被跳过
        val hideA: (String) -> Boolean = { it != "a" }
        assertThat(MenuOrderLogic.occupantAtVisualSlot(flat, MenuOrderLogic.REGION_OUTER, 0, hideA))
            .isEqualTo("b")
        // 正反查互逆
        for (id in listOf("a", "b", "c", "d")) {
            val slot = MenuOrderLogic.visualSlot(flat, id, allVisible)!!
            assertThat(MenuOrderLogic.occupantAtVisualSlot(flat, slot.first, slot.second, allVisible))
                .isEqualTo(id)
        }
    }
}
