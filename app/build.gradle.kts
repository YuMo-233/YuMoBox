import java.text.SimpleDateFormat
import java.util.Date

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("org.jetbrains.kotlin.kapt")
}

android {
    namespace = "com.example.yumoflatimagemanager"
    compileSdk = 36

    // 配置签名信息
    signingConfigs {
        create("release") {
            storeFile = file("signature/REDACTED_KEYSTORE_NAME")
            storePassword = "REDACTED"
            keyAlias = "yumobox"
            keyPassword = "REDACTED"
        }
    }

    defaultConfig {
        applicationId = "com.example.yumoflatimagemanager"
        minSdk = 26
        targetSdk = 36
        versionCode = 43
        versionName = "0.5.21"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        
        // 配置Room数据库schema导出路径
        javaCompileOptions {
            annotationProcessorOptions {
                argument("room.schemaLocation", "$projectDir/schemas")
            }
        }
        // 在构建时注入构建日期，格式为 YYYY-MM-DD HH:mm
        val buildTime = SimpleDateFormat("yyyy-MM-dd HH:mm").format(Date())
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            resValue("string", "app_name", "YuMoBox Debug")
            isMinifyEnabled = false
            isShrinkResources = false
            // 使用不同的图标资源
            manifestPlaceholders["appIcon"] = "@mipmap/debug_icon"
            manifestPlaceholders["appRoundIcon"] = "@mipmap/debug_icon"
        }
        release {
            resValue("string", "app_name", "YuMoBox")
            // R8 仅收缩、不混淆：删除未用代码/资源，保留类名（-dontobfuscate）保证崩溃堆栈可读
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
            // 使用不同的图标资源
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

}

dependencies {

    // 解决依赖冲突
    configurations.all {
        resolutionStrategy {
            force("androidx.core:core:1.13.1")
            exclude(group = "com.android.support", module = "support-compat")
        }
    }

    implementation(libs.androidx.appcompat)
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
    implementation(libs.coil.compose)
    implementation(libs.coil)
    implementation("com.github.bumptech.glide:glide:4.16.0")
    // FileOperator 核心（FileUtils/FileLogger/FileUri/FileOperator 被 rename/copy/move/secure 等路径引用）
    implementation("com.github.javakam:file.core:3.9.0@aar")
    // 移除未使用的imageviewer库
    implementation(libs.photo.view)
    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.room.runtime)
    kapt(libs.androidx.room.compiler)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.exifinterface)

    implementation(libs.exo.core)
    implementation(libs.exo.ui)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.moshi)
    implementation(libs.moshi.kotlin)
    implementation(libs.ms.graph)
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