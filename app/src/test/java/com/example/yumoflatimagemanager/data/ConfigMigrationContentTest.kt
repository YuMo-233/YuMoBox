package com.example.yumoflatimagemanager.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 「迁移内容判据」的纯逻辑回归。
 *
 * 背景：旧迁移在任何标志位缺失时都会写空默认配置，导致首同步用空默认覆盖云端。判据必须只在
 * SharedPreferences 真有用户数据时返回 true；纯默认项（如滚动位置 0）不算内容。
 */
class ConfigMigrationContentTest {

    @Test
    fun `全空 prefs 三项都无内容`() {
        val prefs = emptyMap<String, Any>()
        assertThat(ConfigMigrationContent.hasSecurityContent(prefs)).isFalse()
        assertThat(ConfigMigrationContent.hasAlbumContent(prefs)).isFalse()
        assertThat(ConfigMigrationContent.hasTagContent(prefs)).isFalse()
    }

    @Test
    fun `仅有私密相册名单 只算安全模式有内容`() {
        val prefs = mapOf<String, Any>("private_albums" to "1,2,3")
        assertThat(ConfigMigrationContent.hasSecurityContent(prefs)).isTrue()
        assertThat(ConfigMigrationContent.hasAlbumContent(prefs)).isFalse()
        assertThat(ConfigMigrationContent.hasTagContent(prefs)).isFalse()
    }

    @Test
    fun `安全模式开关为 true 才算内容`() {
        assertThat(ConfigMigrationContent.hasSecurityContent(mapOf("secure_mode_enabled" to true))).isTrue()
        assertThat(ConfigMigrationContent.hasSecurityContent(mapOf("secure_mode_enabled" to false))).isFalse()
    }

    @Test
    fun `仅网格列数键 算相册有内容`() {
        val prefs = mapOf<String, Any>("grid_columns_all" to 3)
        assertThat(ConfigMigrationContent.hasAlbumContent(prefs)).isTrue()
    }

    @Test
    fun `仅排序键 算相册有内容`() {
        val prefs = mapOf<String, Any>("sort_type_all" to "MODIFY_TIME")
        assertThat(ConfigMigrationContent.hasAlbumContent(prefs)).isTrue()
    }

    @Test
    fun `仅滚动位置 不算相册有内容`() {
        // 滚动位置是纯默认项，若算内容就会造出"默认＋新 mtime"文件，退回覆盖云端的老缺陷。
        val prefs = mapOf<String, Any>(
            "grid_scroll_index" to 0,
            "grid_scroll_offset" to 0
        )
        assertThat(ConfigMigrationContent.hasAlbumContent(prefs)).isFalse()
    }

    @Test
    fun `标签筛选状态非空才算内容`() {
        assertThat(ConfigMigrationContent.hasTagContent(mapOf("active_tags" to ""))).isFalse()
        assertThat(ConfigMigrationContent.hasTagContent(mapOf("active_tags" to "1,2"))).isTrue()
        assertThat(ConfigMigrationContent.hasTagContent(mapOf("expanded_tags" to "3"))).isTrue()
    }
}
