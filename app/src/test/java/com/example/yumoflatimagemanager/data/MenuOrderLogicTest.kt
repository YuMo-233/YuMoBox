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

    @Test
    fun `moveMutable_同位置或越界返回false`() {
        val list = mutableListOf("a", "b", "c")
        assertThat(MenuOrderLogic.moveMutable(list, 1, 1)).isFalse()
        assertThat(MenuOrderLogic.moveMutable(list, -1, 0)).isFalse()
        assertThat(MenuOrderLogic.moveMutable(list, 0, 9)).isFalse()
        assertThat(list).containsExactly("a", "b", "c").inOrder()
    }
}
