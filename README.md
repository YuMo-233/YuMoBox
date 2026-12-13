# YuMoBox

<p align="center">
  <a href="https://github.com/YuMo-233/YuMoBox/actions/workflows/build.yml">
    <img src="https://github.com/YuMo-233/YuMoBox/actions/workflows/build.yml/badge.svg" alt="CI">
  </a>
  <img src="docs/images/badges.svg" width="430" alt="Kotlin · Android SDK · Gradle · Jetpack Compose">
  <a href="LICENSE"><img src="docs/images/license.svg" width="120" alt="Apache-2.0"></a>
</p>

**手机里几千张图，找一张要翻半天，想批量打水印还得装电脑软件？YuMoBox 把这些事放回手机本地做完。**

一个纯本地的 Android 相册应用：相册浏览、多级标签、批量水印、隐私加密，全部在设备上完成，图片不上传任何服务器。Kotlin + Jetpack Compose 写的原生应用，最低支持 Android 8.0（API 26）。

![YuMoBox 概览：相册管理、标签系统、水印与隐私](docs/images/overview.svg)

<p align="center">
  <a href="#快速开始">快速开始</a> ·
  <a href="#界面">界面</a> ·
  <a href="#主要功能">主要功能</a> ·
  <a href="#测试与持续集成">测试与持续集成</a> ·
  <a href="#项目结构">项目结构</a> ·
  <a href="#许可证">许可证</a>
</p>

## 快速开始

### 环境要求

- Android Studio Hedgehog (2023.1.1) 或更高版本
- JDK 21（编译目标是 Java 11，但单元测试用 Robolectric 跑 Android SDK 36 需要 JDK 21；在用户级 ~/.gradle/gradle.properties 里配 org.gradle.java.home 指向 JDK 21，或直接用 JAVA_HOME 指向 JDK 21。仓库里的 gradle.properties 不保存本机路径）
- Android SDK 26+（compileSdk / targetSdk 36）
- Gradle 8.13（用仓库自带的 wrapper 即可，不用另装）

### 构建

```bash
git clone https://github.com/YuMo-233/YuMoBox.git
cd YuMoBox

# Linux / macOS
./gradlew assembleDebug

# Windows
gradlew.bat assembleDebug
```

### 跑单元测试

```bash
./gradlew testDebugUnitTest

# 或者用仓库里的脚本（会打印用例摘要）
run-tests.bat
```

测试报告在 `app/build/reports/tests/testDebugUnitTest/index.html`。

> **签名配置**
> 没配 `keystore.properties` 时只能出 debug 包（`assembleRelease` 会因为没有签名配置失败）。
> 需要 release 包时把 `keystore.properties.example` 复制成 `keystore.properties` 再填。

## 界面

<p align="center">
  <img src="docs/images/01-grid.webp" width="230" alt="相册网格">
  <img src="docs/images/02-viewer.webp" width="230" alt="图片查看页">
  <img src="docs/images/06-tags.webp" width="230" alt="标签抽屉">
</p>

<p align="center">相册网格 · 图片查看 · 标签抽屉</p>

## 主要功能

| 功能 | 能做什么 |
| --- | --- |
| 📁 相册管理 | 按目录 / 时间浏览，缩略图网格，多选批量操作 |
| 🏷️ 标签系统 | 多级标签、批量打标、按标签筛图 |
| 🖼️ 图片查看 | 手势缩放、左右滑动、EXIF 信息 |
| 🎨 水印功能 | 批量加文字 / 图片水印，位置与透明度可调 |
| 🔒 隐私安全 | 加密相册、应用内验证，文件不出设备 |
| ✨ 高级功能 | 主题切换、搜索、云盘目录读取 |

## 测试与持续集成

**所有编译、单元测试、变异测试都在 GitHub Actions 上跑，本地不需要装模拟器。**

- 纯 JVM 单元测试：数据层、工具类逻辑。
- Robolectric 宿主测试：Room 数据库、文件与 MediaStore、Compose 界面（跑在 JVM 上，不用真机）。
- Roborazzi 截图测试：Compose 界面的基线截图比对，基线放在 `app/src/test/roborazzi-baselines/`。

`app/src/test` 下 127 个测试文件、1050 个 `@Test` 用例。

```bash
./gradlew testDebugUnitTest
```

CI 只跑 `assembleDebug` + `testDebugUnitTest` + `lintDebug`，不跑 `build`（`build` 会拉 `assembleRelease`，CI 上没有签名配置）。

变异测试（PIT）单独触发，不跟着每次 push 跑。

测试分层设计的来龙去脉见 [docs/adr/0029-testing-layers-robolectric-host-tests.md](docs/adr/0029-testing-layers-robolectric-host-tests.md)。

## 项目结构

```text
YuMoBox/
├── app/                                        主应用模块
│   └── src/main/java/com/example/yumoflatimagemanager/
│       ├── data/                               数据库、仓库、配置与媒体读写
│       ├── domain/                             用例与模型
│       ├── feature/                            按功能切分的界面与逻辑
│       │   ├── album/  cloud/  filter/  media/  mediaops/  nav/
│       │   └── secure/  selection/  share/  tag/  viewer/  watermark/
│       ├── ui/                                 通用 Compose 组件与主题
│       ├── utils/                              工具类
│       ├── media/  mediaops/  sync/  graph/    媒体处理、同步与云盘
│       ├── permissions/  secure/  startup/     权限、隐私与启动
│       ├── common/  composition/  debug/  temp/  auth/
│       └── test/                               测试基建
├── macrobenchmark/                             启动与滚动性能基准
├── docs/                                       文档与 ADR（56 篇）
├── scripts/                                    辅助脚本
└── gradle/libs.versions.toml                   依赖版本集中管理
```

## 配置说明

> **密钥与本地配置**
> `keystore.properties` 已被 `.gitignore` 忽略，绝不入库。
> 模板见 `keystore.properties.example`。

## 贡献

- 提 Issue 说清复现步骤与机型。
- PR 提到 `master` 分支，提交前请确认 CI 绿。

## 许可证

本项目采用 Apache License 2.0 许可证，详见 [LICENSE](LICENSE)。第三方依赖与随包分发的组件说明见 [docs/THIRD_PARTY_NOTICES.md](docs/THIRD_PARTY_NOTICES.md)。

问题与建议请提到 [Issues](https://github.com/YuMo-233/YuMoBox/issues)，版本更新见 [Releases](https://github.com/YuMo-233/YuMoBox/releases)。
