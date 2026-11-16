// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    // com.android.test（macrobenchmark 模块用）与 AGP 同版本，已在 app 的插件 classpath 上；
    // 在此显式 apply false 声明，避免子模块报「classpath 上已有未知版本」。
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}