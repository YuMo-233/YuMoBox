package com.example.yumoflatimagemanager.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Room 版本迁移全链验证（ADR 0029）。
 *
 * 意义：标签历史数据（老用户升级后能不能看到自己的标签）是「算错一行就静默丢数据」的高危区，
 * 而生产用 `fallbackToDestructiveMigration()` 会把迁移失败悄悄变成「清库重建」——
 * 恰恰掩盖 bug。这里用 MigrationTestHelper 绕开 fallback，从每个历史版本升级到 v13 并逐字段校验，
 * 迁移写错会立即显式失败。
 *
 * 依赖 app/build.gradle.kts 里 `sourceSets.test.assets.srcDir(schemas)` 挂载的 schema json。
 */
@RunWith(RobolectricTestRunner::class)
class AppDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    /**
     * 从 1..12 的每个历史版本都能迁移到 13 且结构通过与 13.json 的逐字段比对。
     * 这是最核心的一条：任何一版迁移写错、漏列、列类型不符，都会在这里炸掉。
     */
    @Test
    fun `从每个历史版本升级到 13 结构校验通过`() {
        for (startVersion in 1..12) {
            helper.createDatabase(TEST_DB, startVersion).close()
            helper.runMigrationsAndValidate(
                TEST_DB, 13, /* validateDroppedTables = */ true, *AppDatabase.ALL_MIGRATIONS
            ).close()
        }
    }

    /**
     * v12→v13 的具体换算（ADR 0012）：textSize/offsetX/offsetY 由 px/dp 按 1080 基准换成百分比，
     * imageUri 列改名 imageFile 且值原样保留。这是「数值算错就水印位置全歪」的定点回归。
     */
    @Test
    fun `12 到 13 水印参数百分比换算与改名保值`() {
        helper.createDatabase(TEST_DB, 12).apply {
            execSQL(
                "INSERT INTO watermark_presets " +
                    "(id, name, type, text, textSize, textColor, textBold, imageUri, imageScale, " +
                    "anchor, offsetX, offsetY, alpha, rotation, createdAt, isDefault) " +
                    "VALUES (7, 'p', 'TEXT', 'hi', 21.6, 255, 0, 'content://old/uri', 0.2, " +
                    "'BOTTOM_RIGHT', 10, 10, 200, 0, 1000, 0)"
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(
            TEST_DB, 13, true, *AppDatabase.ALL_MIGRATIONS
        )
        db.query("SELECT id, textSizePct, offsetXPct, offsetYPct, imageFile FROM watermark_presets").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getLong(0)).isEqualTo(7L)          // 主键保留
            assertThat(c.getFloat(1)).isWithin(0.001f).of(2.0f)   // 21.6 / 10.8
            assertThat(c.getFloat(2)).isWithin(0.001f).of(10f / 10.8f)
            assertThat(c.getFloat(3)).isWithin(0.001f).of(10f / 10.8f)
            assertThat(c.getString(4)).isEqualTo("content://old/uri") // 旧引用原样保留
        }
        db.close()
    }

    /**
     * 老版本里的标签数据在升级后仍在（不是被 fallback 清库），并带上 v9 新增字段的默认值。
     */
    @Test
    fun `早期版本已有标签数据升级后不丢失`() {
        helper.createDatabase(TEST_DB, 2).apply {
            execSQL("INSERT INTO tags (id, name, sortOrder) VALUES (1, '老标签', 500)")
            close()
        }

        val db = helper.runMigrationsAndValidate(
            TEST_DB, 13, true, *AppDatabase.ALL_MIGRATIONS
        )
        db.query("SELECT name, imageHashes, migrationStatus FROM tags WHERE id = 1").use { c ->
            assertThat(c.moveToFirst()).isTrue()
            assertThat(c.getString(0)).isEqualTo("老标签")
            assertThat(c.getString(1)).isEqualTo("[]")            // v9 默认值
            assertThat(c.getString(2)).isEqualTo("NOT_STARTED")
        }
        db.close()
    }

    private companion object {
        const val TEST_DB = "migration-test.db"
    }
}
