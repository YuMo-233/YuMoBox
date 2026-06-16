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
}
