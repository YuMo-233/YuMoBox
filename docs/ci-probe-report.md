# YuMoBox 测试上云探针报告

分支 `itm263-ci-probe`，head `455d353`，流水线 `.github/workflows/ci-probe.yml`，run `49154378429`（结论 success）。目的：在 GitHub runner 上验证依赖镜像、JDK、Android SDK、测试任务、变异测试五件事能否跑通。

## 一、8 个 job 的读数

| job | 跑的什么 | 结果 |
| --- | --- | --- |
| a-tencent-test | 阿里云镜像 + 腾讯镜像 wrapper，testDebugUnitTest | BUILD FAILED，46 秒 |
| a2-official-test | 官方仓库优先，testDebugUnitTest | BUILD SUCCESSFUL，5 分 40 秒 |
| b2-jdk17-official-assemble | 官方仓库 + JDK 17，assembleDebug | BUILD SUCCESSFUL，4 分 54 秒 |
| c2-nosdk-official-assemble | 官方仓库、不装 Android SDK，assembleDebug | BUILD FAILED，1 分 7 秒 |
| d-runnersdk-direct-assemble | 官方仓库、直接用 runner 自带 SDK，assembleDebug | BUILD SUCCESSFUL，4 分 56 秒 |
| e-release-no-keystore | 官方仓库，assembleRelease（无签名） | BUILD SUCCESSFUL，5 分 48 秒 |
| f-pit-mutation | 注入 PIT 插件后跑 pitest | job 判 success，但**实际没跑** |
| z-net-probe | curl 逐个探测各仓库 URL | 见第三节 |

## 二、失败原因（原始报错）

- a-tencent-test：`Plugin [id: 'com.google.devtools.ksp', version: '2.0.21-1.0.28', apply: false] was not found in any of the following sources`——阿里云的 central / google / public 在 runner 上返回 502，依赖解析不到。这是本次上云唯一真正的障碍。
- c2-nosdk-official-assemble：`SDK location not found. Define a valid SDK location with an ANDROID_HOME environment variable`——不装 Android SDK 就没法编译。
- f-pit-mutation：`./gradlew: Permission denied`——仓库里 `gradlew` 权限位是 100644，runner 上没执行权限；该步骤写了 `continue-on-error: true`，所以 job 判绿但 PIT 实际没执行。**变异测试上云尚未验证，是本轮唯一未决风险。**

## 三、网络探测表（runner 上 curl 实测）

| URL | 状态码 | 说明 |
| --- | --- | --- |
| maven.aliyun.com/repository/central | 502 | 不可用 |
| maven.aliyun.com/repository/google | 502 | 不可用 |
| maven.aliyun.com/repository/public | 502 | 不可用 |
| maven.aliyun.com/repository/gradle-plugin | 200 | 可用 |
| jitpack.io | 404 | 目标构件不存在 |
| plugins.gradle.org/m2 | 303 | 可用（重定向） |
| repo.maven.apache.org/maven2 | 200 / 302 | 可用 |
| services.gradle.org | 200 | 可用 |

## 四、结论

项目本身没问题：探针失败全部来自镜像与运行环境，不是代码。

1. 阿里云的 central / google / public 在 GitHub runner 上 502、JitPack 目标构件 404，所以依赖解析失败。修法：**只在 CI 里**把 `gradlePluginPortal()` / `google()` / `mavenCentral()` 插到 `settings.gradle.kts` 每个 `repositories {` 块最前面（探针 a2 就是这么做的，`testDebugUnitTest` 全绿）。`settings.gradle.kts` 里的阿里云镜像**保留**，服务本机国内开发者，不改动、不提交。
2. official wrapper 与腾讯镜像 wrapper 在 runner 上都下载成功，wrapper 不用改。
3. JDK：Temurin 21 跑通 `testDebugUnitTest`，JDK 17 跑通 `assembleDebug`。CI 定 JDK 21。
4. Android SDK：**runner 自带 SDK 就够用**（`ANDROID_HOME=/usr/local/lib/android/sdk`，platforms 有 android-36，build-tools 有 36.0.0），不需要 `setup-android`，也不需要 `sdkmanager` 装包。
5. `gradlew` 权限位 100644，CI 第一步必须 `chmod +x gradlew`，否则任何 Gradle 任务都起不来。
6. 变异测试：本轮只验证到「PIT 注入脚本能跑、但 pitest 因权限没真跑」，**上云未验证**。仓库已有自研纯 Python 变异测试脚本 `scripts/mutation_test.py`（逐变异跑 `testDebugUnitTest`，默认走改动目标的快跑），后续实施应优先用它，而不是再试 PIT。

## 五、下一轮实施要覆盖

- `scripts/mutation_test.py` 在云端跑通（需 `chmod +x gradlew` + 官方仓库优先）。
- `lintDebug` 在云端是否可跑（探针未覆盖）。
- 云端完整跑一次 `testDebugUnitTest` 的耗时与结论（探针 a2 已绿，实施时再留证）。
