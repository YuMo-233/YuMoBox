import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.kotlin.android)
}

// 性能度量模块（macrobenchmark）。只做测量、不含业务代码；被测对象是 :app 的 benchmark 变体。
// 为什么单独一个模块：官方要求 com.android.test + targetProjectPath，测量进程与 App 进程分离，
// 否则测量自身开销会污染启动/帧时间数字。见 docs/perf/image-loading.md。
android {
    namespace = "com.example.yumoflatimagemanager.macrobenchmark"
    compileSdk = 36

    // com.android.test 模块默认不带签名配置，安装会报 INSTALL_PARSE_FAILED_NO_CERTIFICATES。
    // 复用 app 的 release keystore 给测量 APK 签名（只影响本测量包，不影响被测 app）。
    // 密钥放仓库内 .secrets/ 目录，由 .gitignore 的 /.secrets/ 排除，不入库；真实值在根目录
    // keystore.properties（同样不入库），无该文件时不创建签名配置（测量包无从安装，属预期）。
    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = if (keystorePropsFile.exists()) {
        Properties().apply { keystorePropsFile.reader(Charsets.UTF_8).use { load(it) } }
    } else null
    // 必填项校验：缺键/空值立刻报错并指向模板，避免裸 NPE（与 app/build.gradle.kts 同一口径）
    keystoreProps?.let { p ->
        val missing = listOf("storeFile", "storePassword", "keyPassword", "keyAlias")
            .filter { p.getProperty(it).isNullOrBlank() }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "keystore.properties 缺必填项：${missing.joinToString(", ")}；" +
                    "请按 keystore.properties.example 补全" +
                    "（不要删除该文件：measurement 模块缺签名配置时将无法安装）"
            )
        }
    }
    if (keystoreProps != null) {
        signingConfigs {
            create("benchmark") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile")!!)
                storePassword = keystoreProps.getProperty("storePassword")!!
                keyAlias = keystoreProps.getProperty("keyAlias")!!
                keyPassword = keystoreProps.getProperty("keyPassword")!!
            }
        }
    }

    defaultConfig {
        // 与被测 App 的 minSdk 对齐（App 是 26）。调低只影响本测量 APK 的可安装下限。
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 允许在模拟器上跑（本项目用 AVD 取相对基线；绝对值以真机 release 包为准）。
        // 不加这条，macrobenchmark 会以 "EMULATOR" 错误直接拒绝执行。
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR"
    }

    // 被测工程。AGP 会据此解析 :app 的基准 variant 并自动安装。
    targetProjectPath = ":app"

    // 让测量 APK 自带 instrumentation（无需 app 侧再建 androidTest 源集）。
    experimentalProperties["android.experimental.self-instrumenting"] = true

    buildTypes {
        create("benchmark") {
            isDebuggable = false
            if (keystoreProps != null) signingConfig = signingConfigs.getByName("benchmark")
            // 与被测 App 的 release 变体对齐（App 侧 benchmark 变体用 release 的收缩/签名）。
            matchingFallbacks += listOf("release")
        }
    }

    // 只构建 benchmark 变体：普通 debug/release 对本模块无意义，能省一半构建时间。
    androidComponents {
        beforeVariants(selector().all()) { variant ->
            variant.enable = variant.buildType == "benchmark"
        }
    }

    // 与 :app 对齐 Java/Kotlin 目标版本，避免 javac(1.8) 与 Kotlin(JDK 21) 不一致报错。
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
}

dependencies {
    implementation(libs.androidx.test.ext.junit.ktx)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}
