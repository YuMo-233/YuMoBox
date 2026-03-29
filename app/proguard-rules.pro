# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Keep line number information for debugging stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep Compose related classes
-keep class androidx.compose.** { *; }
-keep class kotlin.Metadata { *; }

# Keep Room database classes
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep @androidx.room.Dao class *

# Keep Coil image loading classes
-keep class coil.** { *; }
-keep class kotlinx.coroutines.** { *; }

# Keep ExoPlayer classes
-keep class com.google.android.exoplayer2.** { *; }

# Keep FileOperator classes
-keep class com.javakam.file.** { *; }

# Keep PhotoView classes
-keep class com.github.chrisbanes.photoview.** { *; }

# Keep Retrofit and Moshi classes
-keep class retrofit2.** { *; }
-keep class com.squareup.moshi.** { *; }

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
-keepclassmembers class com.example.yumoflatimagemanager.data.local.TagGroupEntity { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.local.TagGroupTagCrossRef { *; }
-keepclassmembers class com.example.yumoflatimagemanager.data.local.TagGroupWithTags { *; }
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

# Keep TagStatistics data class - critical for tag display
-keep class com.example.yumoflatimagemanager.data.local.TagStatistics { *; }

# Keep TagWithChildren data class - critical for tag tree display
-keep class com.example.yumoflatimagemanager.data.local.TagWithChildren { *; }

# Keep TagState class and its members - critical for tag filter functionality
-keep class com.example.yumoflatimagemanager.feature.tag.state.TagState { *; }
-keep class com.example.yumoflatimagemanager.feature.tag.state.TagDialogState { *; }

# Keep TagFilterManager and related managers
-keep class com.example.yumoflatimagemanager.feature.tag.manager.** { *; }

# Keep TagViewModelNew
-keep class com.example.yumoflatimagemanager.feature.tag.TagViewModelNew { *; }

# Keep Compose runtime classes for mutableStateOf delegates
-keep class androidx.compose.runtime.** { *; }

# Keep Kotlin delegation-related classes and methods
-keep class kotlin.jvm.functions.** { *; }

# Keep Kotlin metadata for reflection
-keep class kotlin.Metadata { *; }

# Keep mutableStateOf delegate getters and setters - CRITICAL for Compose state management
-keepclassmembers class * {
    *** get***();
    void set***(...);
}

# Keep all data class members to prevent field removal
-keepclassmembers class * {
    *** component*();
    *** copy(...);
}

# Remove logging in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int i(...);
    public static int w(...);
    public static int d(...);
    public static int e(...);
}

# Keep Microsoft Graph SDK classes
-keep class com.microsoft.graph.** { *; }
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