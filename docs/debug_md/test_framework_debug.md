# 测试框架与运行方式 · 无人调试手册

> 模块范围：跨模块的测试基建 —— 三层测试、Gradle 入口、run-tests.bat、测试规则集、截图基线、已知坑。
> 基线：debug 0.6.4 (versionCode 44) ｜ 实盘盘点 2026-11-09（源码已升 0.6.5/45，锚点以实机 dump 为准）。
> 本文件不重复单模块用例，只给全局入口与公共规则。

---

## 0. 界面入口与锚点元素

本模块描述**测试基建**，没有业务界面；“入口”是 Gradle/脚本，“锚点”是命令与报告路径。

| 用途 | 入口 | 锚点（判断成功的标志） |
|---|---|---|
| 全量单测 | `CI=1 ./run-tests.bat` | 退出码 0 |
| 单类过滤 | `./gradlew :app:testDebugUnitTest --tests "*X*"` | `BUILD SUCCESSFUL` |
| 重录截图基线 | `ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*StableScreensScreenshotTest"` | 基线 PNG 更新 |
| 只编译测试 | `./gradlew :app:compileDebugUnitTestKotlin` | `BUILD SUCCESSFUL` |
| 报告 | `app/build/reports/tests/testDebugUnitTest/index.html` | 用例统计页 |
| 结果 XML | `app/build/test-results/testDebugUnitTest/*.xml` | 失败条目 |

---

## 1. 一句话结论

| 项 | 事实 |
|---|---|
| 规模 | **26 个测试类 / 253 个 `@Test`**，全部在 `app/src/test`（JVM 侧） |
| 分层 | 纯 JVM 单测 + Robolectric 宿主测试 + Roborazzi 截图基线 |
| instrumentation | `app/src/androidTest` 只有 **1 个占位**（`ExampleInstrumentedTest` 断言包名），零覆盖 |
| Espresso / Kakao | 依赖里 **有 Espresso 但零使用**；Kakao 未引入 |
| DI | **无** Hilt/Dagger（object 单例 + 双检锁 + 静态 `AppApplication.appContext`） |
| JUnit | **JUnit4 4.13.2** |
| 模块 | 单模块 `:app`，无 productFlavor |
| JDK | **JDK 21**（`gradle.properties` 的 `org.gradle.java.home`），编译目标 Java 11 |

## 2. 依赖声明位置
- 单元/Compose/Roborazzi：`app/build.gradle.kts:207-224`（版本在 `gradle/libs.versions.toml`）。
- instrumentation：`app/build.gradle.kts:198-203`（`espresso.core` 已声明、零引用）。
- 迁移测试用 `AppDatabase.ALL_MIGRATIONS`（生产代码），保证测的就是跑的那份。

## 3. 测试基建
| 基建 | 文件 | 作用 |
|---|---|---|
| `robolectric.properties` | `app/src/test/resources/` | 全局 `sdk=36` + `application=TestApplication`，改 SDK 只改这里 |
| `TestApplication` | `TestApplication.kt` | 刻意不继承 `AppApplication`，只注入 `appContext` |
| `AppDispatchersRule` | `testutil/` | 用例后还原 `AppDispatchers` |
| `SingletonResetRule` | `testutil/` | 前后重置 `TagFileManager`/`ConfigManager`/`AppDatabase` |
| `TempExternalStorageRule` | `testutil/` | 外部存储指到每用例临时目录（`ShadowEnvironment`） |
| `RoborazziMode` | `testutil/` | 不用 Gradle 插件，读环境变量 `ROBORAZZI_RECORD` |

**三条必知坑（ADR 0029 固化）**：
1. JDK 必须 21+（Robolectric 跑 SDK 36）。
2. `testOptions.unitTests.all { jvmArgs(--add-opens ...) }` 的 **16 条**缺一不可（`app/build.gradle.kts:94-122`）。
3. Room schema 挂在 **debug 源集 assets**（`app/build.gradle.kts:146`）→ 迁移测试必须跑 `testDebugUnitTest`。

---

## 4. 相关测试框架 / Gradle task / 已有用例路径

| # | 命令 | 需模拟器 | 说明 |
|---|---|---|---|
| 1 | `./gradlew :app:testDebugUnitTest` | ❌ | **主力入口**，253 用例全在这 |
| 2 | `./gradlew :app:testReleaseUnitTest` | ❌ | ⚠️ 会因 schema 只在 debug assets 而失败，不要用 |
| 3 | `./gradlew test` | ❌ | 等同 1+2，**会挂** → 用 1 |
| 4 | `./gradlew :app:testDebugUnitTest --tests "*Tag*"` | ❌ | 按类名过滤 |
| 5 | `ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*StableScreensScreenshotTest"` | ❌ | 重录截图基线 |
| 6 | `run-tests.bat` | ❌ | 包装脚本：JDK 21 校验 + 过滤 + 失败摘要 |
| 7 | `run-tests.bat -Filter Tag -Summary` | ❌ | 只跑匹配类，失败列 case |
| 8 | `CI=1 run-tests.bat` | ❌ | **无头模式**（无弹窗/声响/pause），AI 必用 |
| 9 | `./gradlew :app:connectedDebugAndroidTest` | ✅ | 只跑那 1 个占位，无价值 |
| 10 | `./gradlew :app:compileDebugUnitTestKotlin` | ❌ | 只编译测试代码查语法 |

> 自定义 task `generateBuildStamp`（`app/build.gradle.kts:157`）在 `preBuild` 跑，会出现在测试依赖链里（`outputs.upToDateWhen{false}`，每次 1–2 秒）。

**`run-tests.bat` 参数速查**：
```
run-tests.bat                    全量
run-tests.bat -Record            重录 Roborazzi 基线
run-tests.bat -Filter FooTest    只跑类名匹配
run-tests.bat -Summary           失败后列 case
set CI=1 && run-tests.bat        无头（AI/CI 用）
```

## 5. 目录与分层
```
app/src/test/java/com/example/yumoflatimagemanager/
├── FrameworkSmokeTest.kt / ExampleUnitTest.kt
├── data/{ConfigManagerTest, PreferencesManagerTest}
├── data/local/{AppDatabaseMigrationTest, TagDaoTest, WatermarkDaoTest}
├── data/model/{TagDataJsonTest, TagDataTest, TagFileManagerTest, TagGroupFileManagerTest, TagRecycleManagerTest}
├── feature/album/manager/AlbumLoadManagerTest
├── feature/filter/manager/FilterEngineTest
├── feature/tag/manager/{TagRecycleArchiverTest, TagSortOperationsTest}
├── media/{AlbumMembershipTest, MediaManagerQueryTest}
├── sync/{AvatarCacheTest, CloudUploaderTest}
├── ui/components/{DeleteConfirmDialogTest, GridColumnSizeDialogTest}
├── utils/{MediaStoreCompatTest, PinyinLetterTierTest, PinyinUtilsPolyphoneTest}
├── visual/StableScreensScreenshotTest
└── testutil/  (规则类，无 @Test)
app/src/androidTest/java/.../ExampleInstrumentedTest.kt   1 占位
```
| 层 | 类数 | 典型命令 |
|---|---|---|
| 纯 JVM | 12 类 / 139 用例 | 全在 testDebugUnitTest |
| Robolectric（非 Compose） | 11 类 | 同上 |
| Compose + Robolectric | 3 类 | 同上 |
| 合计 | 26 类 / 253 用例 | — |

## 6. 已知的"能跑但要注意"
1. `mockk` 声明但零使用（要用直接 import）。
2. `espresso` 声明但零使用（目前无 instrumented UI 测试）。
3. Roborazzi 刻意不装 Gradle 插件 → 无 `recordRoborazziDebug`，录制靠环境变量。
4. 截图基线目录不能叫 `screenshot*`（`.gitignore` 会吞），现用 `app/src/test/roborazzi-baselines/`，测试包名用 `visual`。
5. `./gradlew test` 会挂 → 永远用 `testDebugUnitTest`。

---

## 7. 测试源码路径速查（各模块）
| 模块 | 主要测试类 |
|---|---|
| 相册 | `media/AlbumMembershipTest`、`feature/album/manager/AlbumLoadManagerTest`、`media/MediaManagerQueryTest`、`ui/components/DeleteConfirmDialogTest`、`ui/components/GridColumnSizeDialogTest` |
| 标签 | `data/local/TagDaoTest`、`data/model/Tag*Test`、`feature/tag/manager/*`、`feature/filter/manager/FilterEngineTest` |
| 设置 | `data/ConfigManagerTest`、`data/PreferencesManagerTest` |
| 登录/云同步 | `sync/AvatarCacheTest`、`sync/CloudUploaderTest` |
| 媒体 | `utils/MediaStoreCompatTest`、`media/*` |
| 水印 | `data/local/WatermarkDaoTest` |
| 框架 | `FrameworkSmokeTest`、`visual/StableScreensScreenshotTest` |

## 8. 缺口总览（跨模块）
| 维度 | 有 | 缺 |
|---|---|---|
| 数据/文件/DB | ✅ 26 类 253 用例 | — |
| ViewModel/State | ❌ 零 | MainViewModel、TagViewModelNew、各 `feature/*/manager/*` 状态机 |
| 界面交互 | ⚠️ 仅 2 个叶子对话框（8 用例） | 约 42 个界面单元 |
| 跨界面流程 | ❌ 零 | 全部 |
| instrumentation | ❌ 1 占位 | 全部 |

> 判定口诀：**数据层测了 ≠ 界面测了**。ADR 0029（测试分层）：新逻辑优先纯 JVM，只有耦合 Android 框架才用 Robolectric。ADR 0009 的教训：release 开 R8 会改坏 Moshi 反射默认值，而 Robolectric 跑在 JVM、不走 R8，**抓不到这类 release 专属回归** → 不能替代 release 冒烟。

---

## 9. 无人调试 SOP（跑测试的无人化流程）

1. **前置**：确认 JDK 为 21（`gradle.properties` 的 `org.gradle.java.home`）；首次跑会下载 Robolectric android-all jar（走阿里云镜像）。
2. **无头执行**：`CI=1 ./run-tests.bat`（无弹窗/无声响/无 pause，返回退出码）；只跑某类用 `CI=1 ./run-tests.bat -Filter "*Tag*"`。
3. **判定**：退出码 0 = 全绿；非 0 时读 `app/build/test-results/testDebugUnitTest/*.xml` 或加 `-Summary` 列失败 case。
4. **排查**：单个失败加 `--info` 看堆栈；只验证语法先跑 `compileDebugUnitTestKotlin`（秒级）。
5. **卡住判定**：① 构建卡在下载依赖 → 检查网络/镜像，不要盲重试；② 编译报 `--add-opens` 相关 → 确认 JDK 21 且 16 条 jvmArgs 完整；③ 迁移测试报找不到 schema → 确认跑的是 `testDebugUnitTest`（非 release）。
6. **黑名单**：不要跑 `./gradlew test` / `testReleaseUnitTest`（schema 不在 release assets，必挂，浪费一轮）。

---

## 10. 关键文件索引

| 主题 | 文件 |
|---|---|
| 测试依赖 | `app/build.gradle.kts:196-224` |
| testOptions / add-opens | `app/build.gradle.kts:90-125` |
| Room schema 挂载 | `app/build.gradle.kts:146` |
| 版本号 | `app/src/main/AndroidManifest.xml`（ADR 0017 决定不写在 build.gradle.kts） |
| 测试运行脚本 | `run-tests.bat` |
| Robolectric 全局配置 | `app/src/test/resources/robolectric.properties` |
| 测试 Application | `app/src/test/java/.../TestApplication.kt` |
| 测试规则集 | `app/src/test/java/.../testutil/` |
| 截图基线 | `app/src/test/roborazzi-baselines/` |
| Room schema | `app/schemas/*/1..13.json` |
| 测试分层决策 | `docs/adr/0029-testing-layers-robolectric-host-tests.md` |
| release 冒烟红线依据 | `docs/adr/0009-json-codegen-and-parse-normalization.md`（R8 专属回归） |
| 调试手册索引 | `docs/debug_md/INDEX.md` |
