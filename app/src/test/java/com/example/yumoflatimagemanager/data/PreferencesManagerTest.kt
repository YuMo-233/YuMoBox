package com.example.yumoflatimagemanager.data

import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.testutil.SingletonResetRule
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * PreferencesManager 行为测试（ADR 0029）。
 *
 * 这批测的是「SharedPreferences 键值读写 + 默认值回退 + 非法枚举兜底」——
 * 排序配置一旦读错就会按错的顺序展示，属于静默错。
 */
@RunWith(RobolectricTestRunner::class)
class PreferencesManagerTest {

    @get:Rule
    val singletons = SingletonResetRule()

    private lateinit var prefs: PreferencesManager

    @Before
    fun setUp() {
        prefs = PreferencesManager.getInstance(ApplicationProvider.getApplicationContext())
    }

    // ==================== 基础类型 ====================

    @Test
    fun `布尔读写与默认值`() {
        assertThat(prefs.getBoolean("k_bool")).isFalse()
        prefs.putBoolean("k_bool", true)
        assertThat(prefs.getBoolean("k_bool")).isTrue()
    }

    @Test
    fun `字符串读写与默认值`() {
        assertThat(prefs.getString("k_str", "def")).isEqualTo("def")
        prefs.putString("k_str", "hello")
        assertThat(prefs.getString("k_str")).isEqualTo("hello")
    }

    @Test
    fun `长整型读写与默认值`() {
        assertThat(prefs.getLong("k_long", -1L)).isEqualTo(-1L)
        prefs.putLong("k_long", 123456L)
        assertThat(prefs.getLong("k_long")).isEqualTo(123456L)
    }

    // ==================== 相册排序配置 ====================

    @Test
    fun `未保存过排序配置时回退默认`() {
        val config = prefs.loadAlbumSortConfig("album-1")
        assertThat(config.type).isEqualTo(SortType.CAPTURE_TIME)
        assertThat(config.direction).isEqualTo(SortDirection.DESCENDING)
    }

    @Test
    fun `保存后可读回相同的排序配置`() {
        val original = SortConfig(SortType.MODIFY_TIME, SortDirection.ASCENDING)
        prefs.saveAlbumSortConfig("album-1", original)
        val loaded = prefs.loadAlbumSortConfig("album-1")
        assertThat(loaded).isEqualTo(original)
    }

    @Test
    fun `不同相册的排序配置互不影响`() {
        prefs.saveAlbumSortConfig("a", SortConfig(SortType.MODIFY_TIME, SortDirection.ASCENDING))
        prefs.saveAlbumSortConfig("b", SortConfig(SortType.CAPTURE_TIME, SortDirection.DESCENDING))
        assertThat(prefs.loadAlbumSortConfig("a").type).isEqualTo(SortType.MODIFY_TIME)
        assertThat(prefs.loadAlbumSortConfig("b").type).isEqualTo(SortType.CAPTURE_TIME)
    }

    @Test
    fun `相册列表排序配置读写`() {
        val original = SortConfig(SortType.MODIFY_TIME, SortDirection.ASCENDING)
        prefs.saveAlbumsSortConfig(original)
        assertThat(prefs.loadAlbumsSortConfig()).isEqualTo(original)
    }

    @Test
    fun `相册列表未保存时默认按修改时间倒序`() {
        val config = prefs.loadAlbumsSortConfig()
        assertThat(config.type).isEqualTo(SortType.MODIFY_TIME)
        assertThat(config.direction).isEqualTo(SortDirection.DESCENDING)
    }

    @Test
    fun `非法枚举字符串回退到默认排序类型`() {
        // 直接写脏值模拟旧版本/手改文件
        prefs.putString("sort_type_x", "NOT_A_REAL_TYPE")
        prefs.putString("sort_direction_x", "SIDEWAYS")
        val config = prefs.loadAlbumSortConfig("x")
        assertThat(config.type).isEqualTo(SortType.CAPTURE_TIME)
        assertThat(config.direction).isEqualTo(SortDirection.DESCENDING)
    }

    // ==================== 网格列数 ====================

    @Test
    fun `网格列数未设置时默认 3`() {
        assertThat(prefs.loadAlbumGridColumns("album-1")).isEqualTo(3)
    }

    @Test
    fun `网格列数设置后可读回`() {
        prefs.saveAlbumGridColumns("album-1", 5)
        assertThat(prefs.loadAlbumGridColumns("album-1")).isEqualTo(5)
    }

    // ==================== 云端账户缓存（ADR 0028） ====================

    @Test
    fun `自动同步开关默认开启`() {
        assertThat(prefs.isAutoSyncEnabled()).isTrue()
        prefs.putAutoSyncEnabled(false)
        assertThat(prefs.isAutoSyncEnabled()).isFalse()
    }

    @Test
    fun `配额缓存读写`() {
        assertThat(prefs.getCachedQuotaTotal()).isEqualTo(0L)
        prefs.putCachedQuota(1000L, 250L)
        assertThat(prefs.getCachedQuotaTotal()).isEqualTo(1000L)
        assertThat(prefs.getCachedQuotaUsed()).isEqualTo(250L)
    }

    @Test
    fun `清除账户缓存后账户相关字段归零`() {
        prefs.putCachedQuota(1000L, 250L)
        prefs.putCachedDisplayName("张三")
        prefs.putCachedAvatarBase64("base64")
        prefs.clearCloudAccountCache()
        assertThat(prefs.getCachedQuotaTotal()).isEqualTo(0L)
        assertThat(prefs.getCachedDisplayName()).isEmpty()
        assertThat(prefs.getCachedAvatarBase64()).isEmpty()
    }

    @Test
    fun `清除排序配置只删排序键`() {
        prefs.saveAlbumSortConfig("a", SortConfig(SortType.MODIFY_TIME, SortDirection.ASCENDING))
        prefs.putCachedDisplayName("保留我")
        prefs.clearAllSortConfigs()
        // 排序配置回到默认
        assertThat(prefs.loadAlbumSortConfig("a").type).isEqualTo(SortType.CAPTURE_TIME)
        // 其他键不受影响
        assertThat(prefs.getCachedDisplayName()).isEqualTo("保留我")
    }
}
