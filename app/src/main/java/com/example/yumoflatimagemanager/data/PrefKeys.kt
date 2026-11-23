package com.example.yumoflatimagemanager.data

/**
 * 共享偏好设置键名常量
 * 避免字符串字面量在多个文件中重复定义
 */
object PrefKeys {
    // 标签状态
    const val ACTIVE_TAGS = "active_tags"
    const val EXCLUDED_TAGS = "excluded_tags"
    const val EXPANDED_TAGS = "expanded_tags"
    const val EXPANDED_REFERENCED_TAGS = "expanded_referenced_tags"
    const val TAG_DRAWER_SCROLL_INDEX = "tag_drawer_scroll_index"

    // 网格滚动
    const val GRID_SCROLL_INDEX = "grid_scroll_index"
    const val GRID_SCROLL_OFFSET = "grid_scroll_offset"

    // 多选底部菜单 DIY 排序（存全部已知 id 的逗号串，渲染时按 visible 过滤）
    const val MENU_ORDER_ALBUM_LIST = "menu_order_album_list"
    const val MENU_ORDER_ALBUM_DETAIL = "menu_order_album_detail"

    // 整理态（DIY 拖拽）提示条是否已展示过（只提示一次）
    const val MENU_EDIT_HINT_SHOWN = "menu_edit_hint_shown"

    // 「我的相册 / 云相册」三态筛选行可点暗示的累计点击次数（前 3 次显示暗示，之后永久不再显示）
    const val TAB_CLICK_HINT_COUNT = "tab_click_hint_count"
}
