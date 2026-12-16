package com.example.yumoflatimagemanager.data.local

import android.content.Context
import android.os.Environment
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

@Database(
    entities = [TagEntity::class, MediaTagCrossRef::class, TagReferenceEntity::class, com.example.yumoflatimagemanager.data.WatermarkPreset::class],
    version = 13,  // 版本 13：水印预设百分比化（textSize/offset dp→pct）+ imageUri→imageFile（ADR 0012）
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
	abstract fun tagDao(): TagDao
	abstract fun watermarkDao(): WatermarkDao

	companion object {
		@Volatile private var INSTANCE: AppDatabase? = null
		fun get(context: Context): AppDatabase = 
			INSTANCE ?: synchronized(this) {
                // 使用默认数据库路径，便于系统管理和备份
                // 数据库文件将存储在应用的内部存储目录中
                INSTANCE ?: Room.databaseBuilder(
					context.applicationContext,
					AppDatabase::class.java,
					"yumo_box.db"
                )
                .addMigrations(*ALL_MIGRATIONS)
                .fallbackToDestructiveMigration() // 添加这行以防止迁移失败
                .build().also { INSTANCE = it }
			}

        /**
         * 全部迁移的单一来源：生产与迁移测试共用同一份，避免测试漏写某一版。
         * 用 getter 而非 val：companion 属性按声明顺序初始化，而迁移定义在下方，
         * val 会在初始化时读到 null。
         */
        internal val ALL_MIGRATIONS: Array<Migration>
            get() = arrayOf(
                MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9,
                MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13
            )

        /**
         * 测试专用：关闭并丢弃单例，让下一个测试重新构建（DAO 测试走内存库，一般不用它；
         * 供「测 get() 真实单例路径」的场景）。生产代码永不调用。
         */
        @androidx.annotation.VisibleForTesting
        internal fun resetForTest() {
            INSTANCE?.close()
            INSTANCE = null
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE tags ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 添加新字段到tags表
                database.execSQL("ALTER TABLE tags ADD COLUMN isExpanded INTEGER NOT NULL DEFAULT 1")
                database.execSQL("ALTER TABLE tags ADD COLUMN imageCount INTEGER NOT NULL DEFAULT 0")
                
                // 创建标签引用关系表（不手动添加外键约束，让Room自动处理）
                database.execSQL("""
                    CREATE TABLE tag_references (
                        parentTagId INTEGER NOT NULL,
                        childTagId INTEGER NOT NULL,
                        PRIMARY KEY(parentTagId, childTagId)
                    )
                """)
                
                // 创建索引
                database.execSQL("CREATE INDEX index_tag_references_childTagId ON tag_references(childTagId)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 为tag_references表添加sortOrder字段
                database.execSQL("ALTER TABLE tag_references ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 创建水印预设表
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS watermark_presets (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        type TEXT NOT NULL,
                        text TEXT,
                        textSize REAL NOT NULL,
                        textColor INTEGER NOT NULL,
                        textBold INTEGER NOT NULL,
                        imageUri TEXT,
                        imageScale REAL NOT NULL,
                        anchor TEXT NOT NULL,
                        offsetX INTEGER NOT NULL,
                        offsetY INTEGER NOT NULL,
                        alpha INTEGER NOT NULL,
                        rotation REAL NOT NULL,
                        createdAt INTEGER NOT NULL,
                        isDefault INTEGER NOT NULL
                    )
                """)
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 添加两套独立的排序字段
                database.execSQL("ALTER TABLE tags ADD COLUMN referencedGroupSortOrder INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE tags ADD COLUMN normalGroupSortOrder INTEGER NOT NULL DEFAULT 0")
                
                // 兼容旧版数据升级策略：
                // 1. 首先将所有现有标签的 sortOrder 复制到 normalGroupSortOrder（保持原有顺序）
                database.execSQL("UPDATE tags SET normalGroupSortOrder = sortOrder")
                
                // 2. 然后根据标签的 sortOrder 值范围来判断它们应该属于哪个组
                // 根据现有代码逻辑：有引用标签的本体标签组使用 1000-99999，无引用标签的本体标签组使用 100000+
                
                // 将有引用标签的本体标签组的标签迁移到 referencedGroupSortOrder
                database.execSQL("""
                    UPDATE tags 
                    SET referencedGroupSortOrder = sortOrder, normalGroupSortOrder = 0
                    WHERE sortOrder >= 1000 AND sortOrder < 100000
                """)
                
                // 将无引用标签的本体标签组的标签保持在 normalGroupSortOrder
                database.execSQL("""
                    UPDATE tags 
                    SET normalGroupSortOrder = sortOrder, referencedGroupSortOrder = 0
                    WHERE sortOrder >= 100000 OR sortOrder = 0
                """)
                
                // 3. 对于 sortOrder = 0 的标签（通常是新创建的），默认放在无引用标签的本体标签组
                // 4. 重新分配排序值，确保每个组内的排序值连续且合理
                
                // 重新分配有引用标签的本体标签组的排序值（从1000开始，间隔1000）
                // 使用兼容旧版本SQLite的方法，避免使用ROW_NUMBER() OVER
                database.execSQL("""
                    UPDATE tags 
                    SET referencedGroupSortOrder = (
                        SELECT (COUNT(*) - 1) * 1000 + 1000
                        FROM tags t2 
                        WHERE t2.referencedGroupSortOrder > 0 
                        AND (
                            t2.sortOrder < tags.sortOrder 
                            OR (t2.sortOrder = tags.sortOrder AND t2.name <= tags.name)
                        )
                    )
                    WHERE referencedGroupSortOrder > 0
                """)
                
                // 重新分配无引用标签的本体标签组的排序值（从1000开始，间隔1000）
                // 使用兼容旧版本SQLite的方法，避免使用ROW_NUMBER() OVER
                database.execSQL("""
                    UPDATE tags 
                    SET normalGroupSortOrder = (
                        SELECT (COUNT(*) - 1) * 1000 + 1000
                        FROM tags t2 
                        WHERE t2.normalGroupSortOrder > 0 
                        AND (
                            t2.sortOrder < tags.sortOrder 
                            OR (t2.sortOrder = tags.sortOrder AND t2.name <= tags.name)
                        )
                    )
                    WHERE normalGroupSortOrder > 0
                """)
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 创建标签组表
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS tag_groups (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        sortOrder INTEGER NOT NULL DEFAULT 0,
                        isDefault INTEGER NOT NULL DEFAULT 0
                    )
                """)

                // 创建标签组与标签的关联表
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS tag_group_tag_cross_ref (
                        tagGroupId INTEGER NOT NULL,
                        tagId INTEGER NOT NULL,
                        PRIMARY KEY(tagGroupId, tagId),
                        FOREIGN KEY(tagGroupId) REFERENCES tag_groups(id) ON DELETE CASCADE,
                        FOREIGN KEY(tagId) REFERENCES tags(id) ON DELETE CASCADE
                    )
                """)

                // 创建索引
                database.execSQL("CREATE INDEX IF NOT EXISTS index_tag_group_tag_cross_ref_tagGroupId ON tag_group_tag_cross_ref(tagGroupId)")
                database.execSQL("CREATE INDEX IF NOT EXISTS index_tag_group_tag_cross_ref_tagId ON tag_group_tag_cross_ref(tagId)")

                // 插入默认的"未分组"标签组
                database.execSQL("INSERT INTO tag_groups (id, name, sortOrder, isDefault) VALUES (1, '未分组', 0, 1)")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 空迁移，仅用于更新版本号
                // 由于我们将标签组数据迁移到了外部文件系统，这里不需要对数据库进行任何更改
            }
        }
        
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 添加 SHA-256 哈希相关字段到 tags 表
                // imageHashes: 存储 JSON 数组字符串
                database.execSQL("ALTER TABLE tags ADD COLUMN imageHashes TEXT NOT NULL DEFAULT '[]'")
                
                // needsMigration: 标记是否需要迁移
                database.execSQL("ALTER TABLE tags ADD COLUMN needsMigration INTEGER NOT NULL DEFAULT 0")
                
                // migrationStatus: 迁移状态（使用 TEXT 存储枚举名称）
                database.execSQL("ALTER TABLE tags ADD COLUMN migrationStatus TEXT NOT NULL DEFAULT 'NOT_STARTED'")
                
                // hashToPathMap: 存储 JSON 对象字符串
                database.execSQL("ALTER TABLE tags ADD COLUMN hashToPathMap TEXT NOT NULL DEFAULT '{}'")
                
                // 初始化：将所有现有标签标记为需要迁移
                // 这样在首次使用时会触发被动迁移
                database.execSQL("UPDATE tags SET needsMigration = 1")
            }
        }
        
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS deleted_images (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        originalPath TEXT NOT NULL,
                        thumbnailPath TEXT NOT NULL,
                        sha256Hash TEXT NOT NULL,
                        associatedTagNames TEXT NOT NULL,
                        associatedTagIds TEXT NOT NULL,
                        deletedAtMillis INTEGER NOT NULL
                    )
                """)
                database.execSQL("CREATE INDEX IF NOT EXISTS index_deleted_images_deletedAtMillis ON deleted_images(deletedAtMillis)")
            }
        }
        
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 标签组已迁移到 JSON 文件存储，删除 Room 中的表
                database.execSQL("DROP TABLE IF EXISTS tag_group_tag_cross_ref")
                database.execSQL("DROP TABLE IF EXISTS tag_groups")
            }
        }
        
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 标签回收站改为 tags_recycle 文件档案（公开目录），删除旧 deleted_images 表
                database.execSQL("DROP TABLE IF EXISTS deleted_images")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // 水印预设百分比化（ADR 0012）：旧 textSize(px)/offsetX|Y(dp) 按 1080 基准换算成
                // 相对目标图宽/高的百分比；imageUri 改名 imageFile（旧 content:// 引用原样保留，
                // 加载时兼容两种形态）。SQLite 不能改列，走重建表。
                database.execSQL(
                    "CREATE TABLE watermark_presets_new (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "name TEXT NOT NULL, " +
                        "type TEXT NOT NULL, " +
                        "text TEXT, " +
                        "textSizePct REAL NOT NULL, " +
                        "textColor INTEGER NOT NULL, " +
                        "textBold INTEGER NOT NULL, " +
                        "imageFile TEXT, " +
                        "imageScale REAL NOT NULL, " +
                        "anchor TEXT NOT NULL, " +
                        "offsetXPct REAL NOT NULL, " +
                        "offsetYPct REAL NOT NULL, " +
                        "alpha INTEGER NOT NULL, " +
                        "rotation REAL NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "isDefault INTEGER NOT NULL)"
                )
                database.execSQL(
                    "INSERT INTO watermark_presets_new " +
                        "(id, name, type, text, textSizePct, textColor, textBold, imageFile, imageScale, " +
                        "anchor, offsetXPct, offsetYPct, alpha, rotation, createdAt, isDefault) " +
                        "SELECT id, name, type, text, textSize/10.8, textColor, textBold, imageUri, imageScale, " +
                        "anchor, offsetX/10.8, offsetY/10.8, alpha, rotation, createdAt, isDefault " +
                        "FROM watermark_presets"
                )
                database.execSQL("DROP TABLE watermark_presets")
                database.execSQL("ALTER TABLE watermark_presets_new RENAME TO watermark_presets")
            }
        }
	}
}


