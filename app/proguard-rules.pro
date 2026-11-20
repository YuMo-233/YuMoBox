# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# 本文件配合 release buildType 的 isMinifyEnabled=true 使用。
# 关键决策（ADR-0005）：
# - 只做"死代码/资源收缩（shrinking）"，不做混淆（-dontobfuscate）。
#   类名/字段名全保留 → 崩溃堆栈可读、Moshi/反射序列化不破坏。
# - 不要添加 `-keep class androidx.compose.**` 这类宽泛 keep：
#   Compose 自带 consumer rules 已覆盖运行时所需，宽 keep 会锁死
#   material-icons-extended 的按引用裁剪（本项目最大体积来源）。

# ---- 不混淆：仅收缩 ----
-dontobfuscate

# Keep line number information for debugging stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep Kotlin metadata for Moshi/Compose 反射
-keep class kotlin.Metadata { *; }

# Keep Room database classes
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep @androidx.room.Dao class *

# Keep Coil image loading classes（coil 无自带 consumer 规则，须显式 keep）
-keep class coil.** { *; }

# ExoPlayer / coroutines / Moshi 均自带官方 consumer 规则，不要再写整库 keep：
# 整库 keep 会把本可裁掉的类锁成存活（seeds 88065→41440 条），直接拖慢 R8 的 graph/Create IR。
# （2026-11-20 R8 单任务 96s→48s 的两处改动之一）

# Keep PhotoView classes
-keep class com.github.chrisbanes.photoview.** { *; }

# Keep FileOperator core (ando.file.core 包，被 rename/copy/move/secure 等路径引用)
-keep class ando.file.** { *; }

# Keep Moshi classes（Retrofit 已移除，仅保留 Moshi 反射序列化所需）
# Moshi 自带 consumer 规则（保 @JsonQualifier/@JsonClass enum 成员等），不再整库 keep

# Moshi codegen 生成的适配器由 Moshi 按类名查找，禁止裁剪（见 ADR 0009）
-keep class **JsonAdapter { <init>(...); }
-keepnames @com.squareup.moshi.JsonClass class *

# 图片身份卡与懒迁移 DTO（ADR 0025）：字段名即 JSON 键，成员不得被裁剪
-keepclassmembers class com.example.yumoflatimagemanager.data.model.TagData$ImageIdentity { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.model.LegacyTagIdentity { *; }

# Keep enums used by Moshi (avoid missing enum constants after obfuscation)
-keep class com.example.yumoflatimagemanager.data.SortType { *; }
-keepclassmembers enum com.example.yumoflatimagemanager.data.SortType { *; }
-keep class com.example.yumoflatimagemanager.data.SortDirection { *; }
-keepclassmembers enum com.example.yumoflatimagemanager.data.SortDirection { *; }
-keep class com.example.yumoflatimagemanager.data.model.MigrationStatus { *; }
-keepclassmembers enum com.example.yumoflatimagemanager.data.model.MigrationStatus { *; }
-keep class com.example.yumoflatimagemanager.data.model.TagGroupData { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.model.TagGroupData { *; }

# Keep config data models so JSON field names are not obfuscated
-keepclassmembers class com.example.yumoflatimagemanager.data.SecurityConfig { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.OrientationGridColumns { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.AlbumConfig { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.ScrollPosition { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.TagConfig { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.WatermarkConfig { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.MigrationConfig { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.SortConfig { *; }

# Keep tag JSON models to avoid field obfuscation (tag_X.json)
-keepclassmembers class com.example.yumoflatimagemanager.data.model.TagData { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.model.TagData$ReferencedTag { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.model.TagData$ParentReference { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.model.TagGroupData { *; }

# Keep Room entities/relations to avoid column/field rename issues
-keepclassmembers class com.example.yumoflatimagemanager.data.local.TagEntity { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.local.MediaTagCrossRef { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.local.TagReferenceEntity { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.local.TagWithChildren { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.WatermarkPreset { *; }

# Generic Room keep rule for annotated members
-keepclassmembers class * {
    @androidx.room.* <fields>;
    @androidx.room.* <methods>;
}

# Keep Room DAO methods - critical for database operations
-keepclassmembers interface * extends androidx.room.Dao {
    *;
}

# Keep TagStatistics / TagWithChildren data classes - critical for tag display
-keep class com.example.yumoflatimagemanager.data.local.TagStatistics { *; }
-keep class com.example.yumoflatimagemanager.data.local.TagWithChildren { *; }

# Keep TagState / TagDialogState - critical for tag filter functionality
-keep class com.example.yumoflatimagemanager.feature.tag.state.TagState { *; }
-keep class com.example.yumoflatimagemanager.feature.tag.state.TagDialogState { *; }

# Keep TagFilterManager and related managers
-keep class com.example.yumoflatimagemanager.feature.tag.manager.** { *; }

# Keep TagViewModelNew
-keep class com.example.yumoflatimagemanager.feature.tag.TagViewModelNew { *; }

# HanLP 拼音引擎：不再整库 keep。已核实词典加载走直接引用（HanLP→PinyinDictionary→
# ResourceIOAdapter→IOUtil.getResourceAsStream），仅 IIOAdapter 按类名反射，默认实现类
# 已由可达性自然保留；保留过宽反而锁死 586 个无用类。
# 回归验证：拼音搜索（PinyinUtils.initHanLpEngine）+ 标签选择页拼音首字母，见 ADR 0036。
# HanLP 内部 CLI（Args）引用 android 不存在的 java.beans.*，且本项目只用 convertToPinyinList，忽略即可
-dontwarn java.beans.**

# Remove verbose logging in release builds
# 只删 v/i/d：保留 w/e，让线上崩溃与告警仍能在 logcat 看到（2026-10-15 因"release 里连异常都被删掉"排查受阻，见 ADR 0009）
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int i(...);
    public static int d(...);
}

# Keep MSAL / okhttp / okio（运行时代码）
-keep class com.microsoft.identity.client.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }

# R8 missing classes warnings suppression (generated by Android Gradle plugin)
-dontwarn com.google.auto.value.AutoValue
-dontwarn com.google.crypto.tink.subtle.Ed25519Sign$KeyPair
-dontwarn com.google.crypto.tink.subtle.Ed25519Sign
-dontwarn com.google.crypto.tink.subtle.Ed25519Verify
-dontwarn com.google.crypto.tink.subtle.X25519
-dontwarn com.google.crypto.tink.subtle.XChaCha20Poly1305
-dontwarn reactor.blockhound.integration.BlockHoundIntegration

# MSAL 传递依赖 com.microsoft.identity:common4j 用 spotbugs-annotations 的 @NonNull/@Nullable/
# @SuppressFBWarnings 标注（109 个类引用）。这些注解在 class 文件里是 RuntimeInvisibleAnnotations
# （RetentionPolicy.CLASS），运行时根本不加载，但注解类本身未随 jar 打包 → R8 报 missing class。
# 这是纯编译期注解的良性告警，忽略不会掩盖任何运行时缺失（AGP 自动生成的 missing_rules.txt 即此三条）。
-dontwarn edu.umd.cs.findbugs.annotations.**