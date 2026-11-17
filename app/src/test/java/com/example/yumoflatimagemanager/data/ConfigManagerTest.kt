package com.example.yumoflatimagemanager.data

import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.utils.SyncRoot
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * ConfigManager 行为测试（ADR 0029）。
 *
 * 重点验证「防覆盖写」语义：读取失败时不能拿默认值把磁盘上完好的用户配置冲掉
 * （ADR 0009 的同类隐患——静默丢用户数据）。
 */
@RunWith(RobolectricTestRunner::class)
class ConfigManagerTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<android.content.Context>()
        ConfigManager.deleteAllConfigFiles()
        ConfigManager.clearCache()
        // ConfigManager.writeConfig 不会自动建目录（生产由 createConfigDirectory 负责），
        // 测试里显式创建，否则 FileOutputStream 失败。
        ConfigManager.createConfigDirectory()
    }

    @After
    fun tearDown() {
        ConfigManager.clearCache()
    }

    @Test
    fun `配置根目录落在同步根 config 下`() {
        val dir = ConfigManager.getConfigRootDirectory()
        assertThat(dir.name).isEqualTo("config")
        // 断言用 SyncRoot.ROOT_NAME 而非字面 "YuMoBox"：debug 构建下实际目录是 YuMoBox_Debug
        assertThat(dir.parentFile?.name).isEqualTo(SyncRoot.ROOT_NAME)
    }

    @Test
    fun `首次读取返回默认值且不写盘`() {
        val cfg = ConfigManager.readThemeConfig()
        assertThat(cfg).isNotNull()
        // 没写过 → 磁盘上不应出现 theme.json（读不写盘，把覆盖决策留给 write）
        assertThat(ConfigManager.getConfigFile("theme.json").exists()).isFalse()
    }

    @Test
    fun `写入后可回读相同内容`() {
        val original = ThemeConfig()
        assertThat(ConfigManager.writeThemeConfig(original)).isTrue()
        ConfigManager.clearCache()
        assertThat(ConfigManager.readThemeConfig()).isEqualTo(original)
    }

    @Test
    fun `滚动条常驻开关随主题配置往返且默认关闭`() {
        // 默认值：老用户的 theme.json 没有该键，反序列化必须补成 false（不能变成 null/崩溃）
        assertThat(ThemeConfig().persistentScrollThumb).isFalse()

        ConfigManager.writeThemeConfig(ThemeConfig(persistentScrollThumb = true))
        ConfigManager.clearCache()
        assertThat(ConfigManager.readThemeConfig().persistentScrollThumb).isTrue()

        ConfigManager.clearCache()
        ConfigManager.writeThemeConfig(ThemeConfig(persistentScrollThumb = false))
        ConfigManager.clearCache()
        assertThat(ConfigManager.readThemeConfig().persistentScrollThumb).isFalse()
    }

    @Test
    fun `老版本主题配置缺少常驻键时按默认关闭读取`() {
        val file = ConfigManager.getConfigFile("theme.json")
        file.parentFile?.mkdirs()
        file.writeText("{\"selectedPresetId\":\"mint_candy\"}")
        ConfigManager.clearCache()
        val cfg = ConfigManager.readThemeConfig()
        assertThat(cfg.selectedPresetId).isEqualTo("mint_candy")
        assertThat(cfg.persistentScrollThumb).isFalse()
    }

    @Test
    fun `写入后磁盘文件真实存在`() {
        ConfigManager.writeTagConfig(TagConfig(deletionRecordTtlDays = 7))
        val file = ConfigManager.getConfigFile("tag.json")
        assertThat(file.exists()).isTrue()
        assertThat(file.readText()).contains("deletionRecordTtlDays")
    }

    @Test
    fun `读失败后磁盘若恢复可读则拒绝覆盖`() {
        val file = ConfigManager.getConfigFile("theme.json")
        // 1) 磁盘存在但损坏 → 读进入 FALLBACK_DUE_TO_READ_ERROR
        file.writeText("{ this is not valid json ")
        assertThat(ConfigManager.readThemeConfig()).isNotNull()

        // 2) 读写之间磁盘变得可读（模拟权限恢复后能读到真实用户数据）
        file.writeText("{\"selectedPresetId\":\"ocean\"}")

        // 3) 此时写入应被拒绝：磁盘可读，应让调用方重新加载，而不是用旧默认值覆盖
        assertThat(ConfigManager.writeThemeConfig(ThemeConfig())).isFalse()
        assertThat(file.readText()).contains("ocean")
    }

    @Test
    fun `磁盘文件损坏且无法恢复时允许覆盖`() {
        val file = ConfigManager.getConfigFile("theme.json")
        file.writeText("{ broken ")
        ConfigManager.readThemeConfig() // FALLBACK 状态

        // 磁盘始终读不出 → 无法挽救，允许用新值覆盖（否则配置永远写不进去）
        assertThat(ConfigManager.writeThemeConfig(ThemeConfig())).isTrue()
        assertThat(file.readText()).doesNotContain("broken")
    }

    @Test
    fun `删除所有配置文件后磁盘清空`() {
        ConfigManager.writeThemeConfig(ThemeConfig())
        ConfigManager.writeTagConfig(TagConfig())
        assertThat(ConfigManager.getConfigRootDirectory().listFiles()).isNotEmpty()

        assertThat(ConfigManager.deleteAllConfigFiles()).isTrue()
        assertThat(ConfigManager.getConfigRootDirectory().listFiles()).isEmpty()
    }

    @Test
    fun `迁移标记读写往返`() {
        assertThat(ConfigManager.isConfigMigrated()).isFalse()
        assertThat(ConfigManager.markConfigMigrated()).isTrue()
        assertThat(ConfigManager.isConfigMigrated()).isTrue()
    }

    @Test
    fun `同步基线直接读盘不缓存`() {
        val state = SyncStateFile(lastRunAt = 999L)
        assertThat(ConfigManager.writeSyncState(state)).isTrue()
        // 不走 ConfigUnit 缓存，写盘后立刻能读到新值
        assertThat(ConfigManager.readSyncState().lastRunAt).isEqualTo(999L)
    }

    @Test
    fun `clearCache 后重新从磁盘加载`() {
        ConfigManager.writeTagConfig(TagConfig(deletionRecordTtlDays = 5))
        // 直接改盘上的值
        val file = ConfigManager.getConfigFile("tag.json")
        file.writeText(file.readText().replace("\"deletionRecordTtlDays\":5", "\"deletionRecordTtlDays\":9"))
        ConfigManager.clearCache()
        assertThat(ConfigManager.readTagConfig().deletionRecordTtlDays).isEqualTo(9)
    }
}
