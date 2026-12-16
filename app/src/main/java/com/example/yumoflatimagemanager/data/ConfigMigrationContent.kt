package com.example.yumoflatimagemanager.data

/**
 * 「SharedPreferences 里是否真有可迁移内容」的纯判定（无 Android 依赖，便于单测/变异）。
 *
 * **存在理由（真机实测缺陷）**：旧迁移在标志位缺失时**无条件**写出 security/album/tag/watermark
 * 四份**空默认**文件，其 mtime＝当刻。于是「清空本地配置后首次启动」时，云端有配置、本地被写出一批
 * 时间戳崭新的空默认，双向同步的三方比对（[com.example.yumoflatimagemanager.sync.engine.SyncPlanner]）
 * 判「本地相对基线全变 → 上传」，**用空默认把云端用户配置覆盖掉**，且真正的「云端→本地」拉取永远
 * 轮不到 album/security/tag（只有 theme 侥幸能下载）。
 *
 * 修法是**消除危险动作**而不是加守卫：只有确实能从 SharedPreferences 迁移出内容时才写盘；
 * 无可迁移内容就一个字节都不写（不产生"默认＋新 mtime"文件），本地缺文件自然走 Planner 的
 * `本地无 + 云端有 + 无基线 → DOWNLOAD`，云端配置被正确拉回。
 *
 * 判定保守性：只认「真的有值」的键。滚动位置等**纯默认值不算内容**——否则照样会造出
 * "默认＋新 mtime"文件，退回原缺陷。
 */
object ConfigMigrationContent {

    // 与 ConfigMigration 中读取 SharedPreferences 的键名逐字一致（见各自常量）。
    private const val PREF_PRIVATE_ALBUMS = "private_albums"
    private const val PREF_SECURE_MODE_ENABLED = "secure_mode_enabled"
    private const val PREF_SORT_TYPE_PREFIX = "sort_type_"
    private const val PREF_SORT_DIRECTION_PREFIX = "sort_direction_"
    private const val PREF_GRID_COLUMNS_PREFIX = "grid_columns_"
    private const val PREF_ALBUMS_SORT_TYPE = "albums_sort_type"
    private const val PREF_ALBUMS_SORT_DIRECTION = "albums_sort_direction"
    private const val PREF_ACTIVE_TAGS = "active_tags"
    private const val PREF_EXCLUDED_TAGS = "excluded_tags"
    private const val PREF_EXPANDED_TAGS = "expanded_tags"
    private const val PREF_EXPANDED_REFERENCED_TAGS = "expanded_referenced_tags"

    /** 安全模式：有私密相册名单或显式开启过安全模式，才算有内容。 */
    fun hasSecurityContent(prefs: Map<String, *>): Boolean =
        (prefs[PREF_PRIVATE_ALBUMS] as? String).orEmpty().isNotEmpty() ||
            (prefs[PREF_SECURE_MODE_ENABLED] as? Boolean) == true

    /**
     * 相册配置：任一「网格列数 / 排序」键存在即算有内容。
     * 刻意**不**把 `grid_scroll_index/offset` 计入——单独一个滚动位置不值得生成 album.json。
     */
    fun hasAlbumContent(prefs: Map<String, *>): Boolean =
        prefs.keys.any { key ->
            key.startsWith(PREF_GRID_COLUMNS_PREFIX) ||
                key.startsWith(PREF_SORT_TYPE_PREFIX) ||
                key.startsWith(PREF_SORT_DIRECTION_PREFIX)
        } || prefs.containsKey(PREF_ALBUMS_SORT_TYPE) || prefs.containsKey(PREF_ALBUMS_SORT_DIRECTION)

    /** 标签配置：只有"筛选/展开状态"这类真正的用户选择，非空的字符串键才算内容。 */
    fun hasTagContent(prefs: Map<String, *>): Boolean = listOf(
        PREF_ACTIVE_TAGS, PREF_EXCLUDED_TAGS, PREF_EXPANDED_TAGS, PREF_EXPANDED_REFERENCED_TAGS
    ).any { (prefs[it] as? String).orEmpty().isNotEmpty() }
}
