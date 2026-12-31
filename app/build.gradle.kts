import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.example.yumoflatimagemanager"
    compileSdk = 36

    // 读取签名配置（密钥放仓库内 .secrets/ 目录，由 .gitignore 的 /.secrets/ 排除，不入库；
    // 真实值在根目录 keystore.properties，同样不入库；仓库里只留 keystore.properties.example 作为填写模板）
    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = if (keystorePropsFile.exists()) {
        Properties().apply { keystorePropsFile.reader(Charsets.UTF_8).use { load(it) } }
    } else null

    // 必填项校验：文件存在但缺键/空值时立刻报错并指向模板，避免裸 NPE。
    // （文件本身不存在不算错：release/benchmark/chroma 不签名属预期，发版入口 build-release.bat 会明确提示）
    keystoreProps?.let { p ->
        val missing = listOf("storeFile", "storePassword", "keyPassword", "keyAlias")
            .filter { p.getProperty(it).isNullOrBlank() }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "keystore.properties 缺必填项：${missing.joinToString(", ")}；" +
                    "请按 keystore.properties.example 补全，或删除该文件以构建未签名变体"
            )
        }
    }

    // 仅当本地配置存在时才创建 release 签名配置
    if (keystoreProps != null) {
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile")!!)
                storePassword = keystoreProps.getProperty("storePassword")!!
                keyAlias = keystoreProps.getProperty("keyAlias")!!
                keyPassword = keystoreProps.getProperty("keyPassword")!!
            }
        }
    }

    defaultConfig {
        applicationId = "com.example.yumoflatimagemanager"
        minSdk = 26
        targetSdk = 36
        // 版本号在 app/src/main/AndroidManifest.xml 里（android:versionCode / android:versionName）。
        // 原因见 ADR 0017：versionCode 写在这里时，每次改版本号都要改本文件 → 配置缓存失效重配置（约 14s）
        // + BuildConfig.java 变动 → Kotlin/KSP/dex 全链路重跑，实测 140s；搬到清单后约 55s。
        // AGP 在 defaultConfig 未指定 versionCode 时，直接采用合并清单里的值（已用 aapt2 验证 APK 内版本正确）。

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 色度验收开关：默认关闭，只有 chroma 变体（见下方 buildTypes）覆盖为 true。
        // 定义为编译期常量而非运行时开关——Kotlin 会对 `if (BuildConfig.CHROMA)` 做死代码消除，
        // 关闭变体的探针调用整段不进 dex；ChromaProbe 随之无引用，被 R8 收缩整体删除。
        buildConfigField("boolean", "CHROMA", "false")

        // 【2026-10-18 移除 BuildConfig.BUILD_TIME】曾在此写：
        //   val buildTime = SimpleDateFormat(...).format(Date())
        //   buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        // 两个问题叠加：① 配置缓存命中时 Date() 被冻住，值永远停在首次配置时刻；
        // ② 配置缓存 key 含命令行任务组合，换一种调用方式（如 clean assembleRelease）就会重配置 →
        //    时间戳变 → BuildConfig.java 变 → compileReleaseKotlin 与 minifyReleaseWithR8 的输入指纹全部失效，
        //    R8 永远无法命中构建缓存（实测每轮多花约 2 分钟，且 R8 本身是 @CacheableTask，白白浪费）。
        // 真实构建时间由下方 generateBuildStamp 任务在执行阶段写入 assets/build_time.txt，运行时读它。
        // 若该文件意外缺失，关于页回退显示“未知”，不再依赖任何编译期常量。
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            resValue("string", "app_name", "YuMoBox Debug")
            isMinifyEnabled = false
            isShrinkResources = false
            // 使用正式图标资源（原来指向隐私相册照片生成的 debug_icon，已删除）
            manifestPlaceholders["appIcon"] = "@mipmap/yumo"
            manifestPlaceholders["appRoundIcon"] = "@mipmap/yumo"
        }
        release {
            resValue("string", "app_name", "YuMoBox")
            // R8 仅收缩、不混淆：删除未用代码/资源，保留类名（-dontobfuscate）保证崩溃堆栈可读
            // 默认规则用非 optimize 版：R8 单任务耗时 46% 在 "Run center tasks → Create IR"
            //（为每个存活方法建中间表示），关优化阶段可整段省掉；shrink（死代码/资源删除）不受影响。
            // 实测单任务 96s→48s，代价是 dex 体积约 +18%（优化阶段的内联/合并等不再做）。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
            // 无本地 keystore.properties 时不签名（见文件上方说明）
            if (keystoreProps != null) signingConfig = signingConfigs.getByName("release")
            // 使用不同的图标资源
            manifestPlaceholders["appIcon"] = "@mipmap/yumo"
            manifestPlaceholders["appRoundIcon"] = "@mipmap/yumo"
        }
        // 性能度量专用变体（macrobenchmark 的 targetProjectPath 会对到它）。
        // 必须与 release 同配置（收缩/签名/图标占位符），否则 benchmark 数字不代表真实发布包；
        // 缺 manifestPlaceholders 会直接让清单合并因 ${appIcon} 失败。
        create("benchmark") {
            resValue("string", "app_name", "YuMoBox")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
            // 无本地 keystore.properties 时不签名（见文件上方说明）
            if (keystoreProps != null) signingConfig = signingConfigs.getByName("release")
            manifestPlaceholders["appIcon"] = "@mipmap/yumo"
            manifestPlaceholders["appRoundIcon"] = "@mipmap/yumo"
        }
        // 色度捕捉验收专用变体：配置与 benchmark/release 一致（收缩/签名/图标），数字代表真实发布包；
        // 仅在此变体里启用程序化色度探针（MAGENTA 未加载标记 / RED 点击未就绪标记 / 帧与清零计时）。
        // 探针钩子在 main 代码里由 BuildConfig.CHROMA 守卫——其余变体 CHROMA=false，Kotlin 死代码消除
        // 让钩子整段不进 dex，ChromaProbe 无引用被 R8 收缩删类，正式包零开销。
        create("chroma") {
            applicationIdSuffix = ".chroma"
            buildConfigField("boolean", "CHROMA", "true")
            resValue("string", "app_name", "YuMoBox Chroma")
            // 注意：不要设 isDebuggable=true。它会让 ART 走解释执行，性能指标整体劣化
            // （实测冷启动从 ~400ms 劣化到 ~1200ms），色度验收必须测真实性能。
            // 需要 run-as 取证时临时加，做完立刻撤。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
            // 无本地 keystore.properties 时不签名（见文件上方说明）
            if (keystoreProps != null) signingConfig = signingConfigs.getByName("release")
            manifestPlaceholders["appIcon"] = "@mipmap/yumo"
            manifestPlaceholders["appRoundIcon"] = "@mipmap/yumo"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
    }

    // ===== 单元测试（ADR 0029）=====
    // 【并行度】把测试类分摊到多个测试 JVM 并行跑，压掉单体 test task 的墙钟时间。
    // 默认按 CPU 核数自动取 min(4, 核数/4)（16g/20 核机器 = 4，兼顾吞吐与内存：
    // 每个 fork 峰值约 2g）。可用环境变量 YUMO_TEST_FORKS 覆盖（=1 恢复纯串行）。
    // 之所以「随测试类数量增长仍能压在预算内」，是因为 fork 数不写死、按机器核数自适应，
    // 加更多测试只是每个 fork 多跑几个类，墙钟近似线性于「类数 / fork 数」而非类数本身。
    // 只影响 testDebugUnitTest 的 fork 数，不改编译产物、不改断言，覆盖率/通过率不变。
    val cpu = Runtime.getRuntime().availableProcessors()
    val autoForks = (cpu / 4).coerceIn(1, 4)
    val testForks = (System.getenv("YUMO_TEST_FORKS") ?: autoForks.toString())
        .toIntOrNull()?.coerceAtLeast(1) ?: autoForks
    testOptions {
        unitTests {
            // Robolectric 需要读取合并后的清单与资源，否则 @Config/资源查找失败
            isIncludeAndroidResources = true
            all {
                // 并行 fork 数（见上方说明）。env 进配置缓存 key：设了值会重配置一次，之后命中。
                it.maxParallelForks = testForks
                // Windows 的 8.3 临时目录别名不同于真实路径。让测试卷一开始就使用规范路径。
                if (File.separatorChar == '\\') {
                    it.systemProperty("java.io.tmpdir", file(System.getProperty("java.io.tmpdir")).canonicalPath)
                }
                // Robolectric 运行期按需下载 android-all 框架 jar，指向阿里云镜像（与项目仓库策略一致）
                it.systemProperty("robolectric.dependency.repo.url", "https://maven.aliyun.com/repository/central")
                it.systemProperty("robolectric.dependency.repo.id", "aliyun")
                it.maxHeapSize = "2g"
                // JDK 17+ 跑 Robolectric 必须开放这些 JDK 内部包（官方要求，缺一即失败）
                it.jvmArgs(
                    "--add-opens=java.base/java.lang=ALL-UNNAMED",
                    "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
                    "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
                    "--add-opens=java.base/java.io=ALL-UNNAMED",
                    "--add-opens=java.base/java.net=ALL-UNNAMED",
                    "--add-opens=java.base/java.nio=ALL-UNNAMED",
                    "--add-opens=java.base/java.text=ALL-UNNAMED",
                    "--add-opens=java.base/java.util=ALL-UNNAMED",
                    "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
                    "--add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED",
                    "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
                    "--add-opens=java.base/sun.nio.cs=ALL-UNNAMED",
                    "--add-opens=java.base/sun.security.action=ALL-UNNAMED",
                    "--add-opens=java.base/sun.util.calendar=ALL-UNNAMED",
                    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
                    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED"
                )
            }
        }
    }

    // 打包选项
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
            excludes += "/META-INF/LICENSE"
            excludes += "/META-INF/LICENSE.txt"
            excludes += "/META-INF/license.txt"
            excludes += "/META-INF/NOTICE"
            excludes += "/META-INF/NOTICE.txt"
            excludes += "/META-INF/notice.txt"
            excludes += "/META-INF/ASL2.0"
            excludes += "/META-INF/*.kotlin_module"
        }
    }

    // 把已导出的 Room schema 挂进 debug 变体 assets：MigrationTestHelper 从 assets 读 1..13.json。
    // 注意不能用 test 源集——AGP 8.13 的单元测试不合并 test 源集 assets（generateDebugUnitTestAssets 是空任务），
    // 它只读对应变体的合并 assets（mergeDebugAssets）。挂 debug 源集即可被单元测试读到，且不进 release 包。
    sourceSets.getByName("debug").assets.srcDir("$projectDir/schemas")

}

// ===== KSP 配置 =====
// Room 的 schema 导出：kapt 时代用 javaCompileOptions.annotationProcessorOptions 传参，
// KSP 不走 javac 选项，必须用 ksp { arg(...) }，否则 schema 会静默不更新。
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// ===== 真实构建时间（配置缓存友好）=====
// 用一个“每次构建都执行”的脚本任务，在执行阶段把当前时间写进 assets/build_time.txt，
// 再由 assets 打包进 APK；运行时读该文件即可拿到真实构建时间。
val buildStampAssetsDir = layout.buildDirectory.dir("generated/buildstamp/assets")

val generateBuildStamp = tasks.register("generateBuildStamp") {
    group = "build"
    description = "生成真实构建时间戳（assets/build_time.txt），每次构建都刷新"
    val outputDir = buildStampAssetsDir
    outputs.upToDateWhen { false }   // 每次都重新生成，不被 up-to-date 检查跳过
    outputs.cacheIf { false }        // 不参与构建缓存，避免恢复旧时间戳
    outputs.dir(outputDir)
    doLast {
        val dir = outputDir.get().asFile
        dir.mkdirs()
        File(dir, "build_time.txt").writeText(
            SimpleDateFormat("yyyy-MM-dd HH:mm").format(Date())
        )
    }
}

// 把生成目录并入 assets，并保证在任何资源合并/打包之前先跑
android.sourceSets.getByName("main").assets.srcDir(buildStampAssetsDir)
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(generateBuildStamp) }

dependencies {

    // 解决依赖冲突
    configurations.all {
        resolutionStrategy {
            force("androidx.core:core:1.13.1")
            exclude(group = "com.android.support", module = "support-compat")
        }
    }

    implementation(libs.androidx.appcompat)
    // 权限框架（XXPermissions，jitpack）：自带窄混淆规则，不锁 R8 seeds
    implementation("com.github.getActivity:XXPermissions:28.3")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.viewpager2)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    // 只导入需要的图标，减少包大小
    implementation(libs.androidx.compose.material.icons.extended)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    // ==== 单元测试框架（ADR 0029）====
    // 注意：Roborazzi 刻意不装 Gradle 插件（会注入任务/systemProperty，触碰配置缓存红线），
    // 录制/校验由测试侧读环境变量 ROBORAZZI_RECORD 决定，见 run-tests.bat。
    testImplementation(libs.androidx.junit)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.test.ext.junit.ktx)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.truth)
    testImplementation(libs.turbine)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.mockwebserver)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.compose.ui.test.manifest)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    implementation(libs.coil.compose)
    implementation(libs.coil)
    implementation("com.github.bumptech.glide:glide:4.16.0")
    // FileOperator 核心（FileUtils/FileLogger/FileUri/FileOperator 被 rename/copy/move/secure 等路径引用）
    implementation("com.github.javakam:file.core:3.9.0@aar")
    // 移除未使用的imageviewer库
    implementation(libs.photo.view)
    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.exifinterface)
    // macrobenchmark 冷启动/CompilationMode 需要 profileinstaller 才能由 shell 杀进程并注入编译产物
    implementation(libs.androidx.profileinstaller)

    implementation(libs.exo.core)
    implementation(libs.exo.ui)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.moshi)
    implementation(libs.moshi.kotlin)
    // Moshi codegen：把反射适配器换成编译期生成的适配器，消除"R8 下 JSON 缺失字段不走默认值"的问题（见 ADR 0009）
    // 已从 kapt 迁到 KSP：kapt 不支持语言版本 2.0+，会把整模块降级到 1.9（丢掉 K2），且每次改动全量重生成桩
    ksp(libs.moshi.kotlin.codegen)
    implementation("androidx.paging:paging-compose:3.3.2")
    implementation("sh.calvin.reorderable:reorderable:3.0.0")
    
    // MSAL (Microsoft Authentication Library) for Android
    implementation("com.microsoft.identity.client:msal:5.3.1")
    implementation("androidx.browser:browser:1.8.0")
    
    // tiny-pinyin for pinyin search
    implementation("com.belerweb:pinyin4j:2.5.0")
    // HanLP portable：多音字上下文消歧（仅拼音转换，词典内嵌 jar 零配置）
    // ADR-0005：使用本地瘦身 jar（裁剪人/地/机构/分词/停用词等闲置词典，
    // 词典数据源自 HanLP portable-1.8.6，仅供非商业研究使用，见 docs/THIRD_PARTY_NOTICES.md）
    implementation(files("libs/hanlp-portable-slim-1.8.6.jar"))
}
