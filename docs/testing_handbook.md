# YuMoBox 测试与无人调试手册

> 配套文档：`docs/debug_map.md`（界面入口地图，本手册第二/三部分直接复用）
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD `YuMoBox` (API 34) ｜ 盘点日期 2026-11-09
>
> 本手册只描述**已存在**的事实。凡是"项目里还没有"的一律标 TODO，不做推荐性扩写。

---

# 一、测试框架与入口命令

## 1.1 一句话结论

| 项 | 事实 |
|---|---|
| 规模 | **26 个测试类 / 253 个 `@Test`**，全部在 `app/src/test`（JVM 侧） |
| 分层 | 纯 JVM 单测（10 类）+ Robolectric 宿主测试（14 类）+ Roborazzi 截图基线（1 类，同时是 Robolectric） |
| **instrumentation** | `app/src/androidTest` 只有 **1 个占位测试**（`ExampleInstrumentedTest`，断言包名），**实际零覆盖** |
| Espresso / Kakao / Barista | 依赖里**没有**，源码里**零处** |
| Hilt / Dagger 测试组件 | 项目**无 DI 框架**（object 单例 + 双检锁 + 静态 `AppApplication.appContext`） |
| JUnit 版本 | **JUnit4 4.13.2**，无 JUnit5 |
| 模块 | 单模块 `:app`，**无 productFlavor** |
| 运行 JDK | **JDK 21**（`gradle.properties` 的 `org.gradle.java.home`），编译目标仍是 Java 11 |

## 1.2 依赖声明位置

**唯一位置：`app/build.gradle.kts:207-224`**（版本号在 `gradle/libs.versions.toml`）。

```kotlin
// ==== 单元测试框架（ADR 0029）====
testImplementation(libs.androidx.junit)              // androidx.test.ext:junit 1.2.1
testImplementation(libs.androidx.test.core.ktx)
testImplementation(libs.androidx.test.ext.junit.ktx)
testImplementation(libs.robolectric)                 // 4.17
testImplementation(libs.kotlinx.coroutines.test)
testImplementation(libs.mockk)                       // 1.13.13 —— 已声明，实际零使用
testImplementation(libs.truth)                       // 1.4.4
testImplementation(libs.turbine)                     // 1.2.0
testImplementation(libs.androidx.room.testing)
testImplementation(platform(libs.androidx.compose.bom))
testImplementation(libs.androidx.compose.ui.test.junit4)
testImplementation(libs.androidx.compose.ui.test.manifest)
testImplementation(libs.roborazzi)                   // 1.59.0
testImplementation(libs.roborazzi.compose)
testImplementation(libs.roborazzi.junit.rule)
```

instrumentation 侧（`app/build.gradle.kts:198-203`）：

```kotlin
androidTestImplementation(libs.androidx.junit)
androidTestImplementation(libs.androidx.espresso.core)          // 3.5.1 —— 已声明，零使用
androidTestImplementation(platform(libs.androidx.compose.bom))
androidTestImplementation(libs.androidx.compose.ui.test.junit4)
```

> ⚠️ 注意：**Espresso 只在 androidTest 声明了，但源码零引用**。别以为有 Espresso 测试。

## 1.3 框架盘点表

| 类别 | 工具 | 版本 | 声明位置 | 实际使用 | 用途 |
|---|---|---|---|---|---|
| 单元 | JUnit4 | 4.13.2 | `libs.versions.toml:6` | ✅ 26 个类全用 | `@Test` / `@Rule` |
| 单元 | Truth | 1.4.4 | `libs.versions.toml:84` | ✅ 13 个文件 | 断言 |
| 单元 | kotlinx-coroutines-test | — | `libs.versions.toml:82` | ✅ 2 个文件（`TagDaoTest`/`WatermarkDaoTest`） | `runTest` |
| 单元 | Turbine | 1.2.0 | `libs.versions.toml:85` | ✅ 2 个文件 | Flow 断言 |
| 单元 | MockK | 1.13.13 | `libs.versions.toml:83` | ❌ **声明但 0 使用** | — |
| Android | Robolectric | 4.17 | `libs.versions.toml:79` | ✅ 14 个类 `@RunWith(RobolectricTestRunner)` | JVM 上跑 Android 框架 |
| Android | AndroidJUnit4 runner | 1.2.1 | androidTest | ⚠️ 仅占位测试 | — |
| UI | Compose UI Test | BOM | `testImplementation` + `androidTestImplementation` | ✅ 3 个类（`createComposeRule`） | Compose 交互 |
| UI | Espresso | 3.5.1 | androidTest | ❌ **声明但 0 使用** | — |
| 截图 | Roborazzi | 1.59.0 | `libs.versions.toml:87-89` | ✅ 1 个类 | 像素回归基线 |
| DB | Room testing（MigrationTestHelper） | — | `libs.versions.toml:86` | ✅ `AppDatabaseMigrationTest` | 迁移 1→13 全链校验 |
| DI | Hilt / Dagger | — | **未引入** | — | 项目用 object 单例，无 DI |

## 1.4 关键测试基建（决定你能不能写新测试）

| 基建 | 文件 | 作用 |
|---|---|---|
| `robolectric.properties` | `app/src/test/resources/` | 全局 `sdk=36` + `application=TestApplication`。**改 SDK 只改这一个文件** |
| `TestApplication` | `app/src/test/java/.../TestApplication.kt` | 刻意**不继承** `AppApplication`，避免触发前台服务与 WorkManager；只注入 `appContext` |
| `AppDispatchersRule` | `testutil/` | 用例后还原 `AppDispatchers`，防跨用例污染 |
| `SingletonResetRule` | `testutil/` | 前后重置 `TagFileManager`/`ConfigManager`/`AppDatabase` 等全局单例 |
| `TempExternalStorageRule` | `testutil/` | 把外部存储指到每用例专属临时目录（`ShadowEnvironment`） |
| `RoborazziMode` | `testutil/` | **不用 Roborazzi Gradle 插件**（会动 systemProperty 触碰配置缓存红线），改读环境变量 `ROBORAZZI_RECORD` |
| `AppDatabase.ALL_MIGRATIONS` | 生产代码 | 迁移测试直接引用，保证测的就是跑的那份 |

**三个必知的坑（ADR 0029 已固化）：**

1. **JDK 必须 21+**。Robolectric 要跑 SDK 36，JDK 17 以下直接失败；`run-tests.bat` 会前置校验并报错。
2. **`testOptions.unitTests.all { jvmArgs("--add-opens=...") }` 的 **16 条** `--add-opens` 缺一不可**（`app/build.gradle.kts:94-122`）。这是 JDK 17+ 跑 Robolectric 的官方要求。
3. **Room schema 挂在 `debug` 源集的 assets**（`app/build.gradle.kts:146`），不是 `test` 源集。原因写在注释里：AGP 8.13 的单元测试**不合并 test 源集 assets**，只能读变体的合并 assets。所以迁移测试必须跑 `testDebugUnitTest`，跑 `testReleaseUnitTest` 会找不到 schema。

## 1.5 Gradle 测试入口清单

| # | 命令 | 需要模拟器 | 耗时 | 网络 | 说明 |
|---|---|---|---|---|---|
| 1 | `./gradlew :app:testDebugUnitTest` | ❌ | 中（首次需下载 Robolectric android-all jar，走阿里云镜像；后续 1–3 分钟） | 首次要 | **主力入口**。253 个用例全在这 |
| 2 | `./gradlew :app:testReleaseUnitTest` | ❌ | 中 | 首次要 | ⚠️ **源码推导：会因 schema 只在 debug assets 而失败**（未实跑验证，见 §1.4 坑 3），不要用 |
| 3 | `./gradlew test` | ❌ | 中 | 首次要 | 等同 1+2，**同样会挂** → 用 1 |
| 4 | `./gradlew :app:testDebugUnitTest --tests "*Tag"` | ❌ | 短 | 首次要 | 按类名过滤 |
| 5 | `ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*StableScreensScreenshotTest"` | ❌ | 短 | 首次要 | 重录截图基线 |
| 6 | `run-tests.bat` | ❌ | 中 | 首次要 | 包装脚本：JDK 21 校验 + 过滤 + 失败摘要 |
| 7 | `run-tests.bat -Filter Tag -Summary` | ❌ | 短 | 首次要 | 只跑匹配类，失败时列 case |
| 8 | `run-tests.bat -Record` | ❌ | 中 | 首次要 | 录制模式 |
| 9 | `CI=1 run-tests.bat` | ❌ | 中 | 首次要 | **无头模式**（无弹窗/无声音/无 pause），AI 必用 |
| 10 | `./gradlew :app:connectedDebugAndroidTest` | ✅ **必须** | 长 | — | 只跑那 1 个占位测试，**实际无价值** |
| 11 | `./gradlew :app:connectedAndroidTest` | ✅ | 长 | — | 同上 |
| 12 | `./gradlew :app:compileDebugUnitTestKotlin` | ❌ | 短 | 首次要 | 只编译测试代码，快速查语法错 |
| 13 | `./gradlew :app:testDebugUnitTest --tests "*X" --info` | ❌ | 中 | 首次要 | 排查失败原因 |

> 自定义 task：`generateBuildStamp`（`app/build.gradle.kts:157`）会在 `preBuild` 跑，写 `assets/build_time.txt`。它**不是测试 task**，但会出现在测试构建的依赖链里，`outputs.upToDateWhen { false }` 意味着每次测试构建都会重跑它（1–2 秒）。

**`run-tests.bat` 参数速查**：

```
run-tests.bat                     全量
run-tests.bat -Record             重录 Roborazzi 基线
run-tests.bat -Filter FooTest     只跑类名匹配的
run-tests.bat -Summary            失败后列 case（读 JUnit XML）
set CI=1 && run-tests.bat         无头（AI/CI 用）
```

## 1.6 测试源码目录与职责

```
app/src/test/java/com/example/yumoflatimagemanager/
├── FrameworkSmokeTest.kt          3   框架冒烟（Robolectric 起没起、TestApplication 生效）
├── ExampleUnitTest.kt            1   模板残留
├── data/
│   ├── ConfigManagerTest.kt      10  配置持久化
│   ├── PreferencesManagerTest.kt 15  偏好读写
│   ├── local/
│   │   ├── AppDatabaseMigrationTest.kt  3   Room 1→13 迁移全链
│   │   ├── TagDaoTest.kt               23   标签 DAO
│   │   └── WatermarkDaoTest.kt          7   水印 DAO
│   └── model/
│       ├── TagDataJsonTest.kt          4   JSON 往返
│       ├── TagDataTest.kt             17   标签模型
│       ├── TagFileManagerTest.kt      14   标签文件层（防覆盖）
│       ├── TagGroupFileManagerTest.kt  9   标签组文件层
│       └── TagRecycleManagerTest.kt    7   回收站
├── feature/
│   ├── album/manager/AlbumLoadManagerTest.kt        5   相册加载
│   ├── filter/manager/FilterEngineTest.kt          13   筛选引擎
│   └── tag/manager/
│       ├── TagRecycleArchiverTest.kt                8   归档
│       └── TagSortOperationsTest.kt                15   排序
├── media/
│   ├── AlbumMembershipTest.kt                       18   相册归属
│   └── MediaManagerQueryTest.kt                     10   MediaStore 查询
├── sync/
│   ├── AvatarCacheTest.kt                           3   头像缓存
│   └── CloudUploaderTest.kt                        28   云上传
├── ui/components/
│   ├── DeleteConfirmDialogTest.kt                   4   Compose 交互
│   └── GridColumnSizeDialogTest.kt                  4   Compose 交互
├── utils/
│   ├── MediaStoreCompatTest.kt                      3
│   ├── PinyinLetterTierTest.kt                      9
│   └── PinyinUtilsPolyphoneTest.kt                 18
├── visual/StableScreensScreenshotTest.kt            2   像素基线
└── testutil/                        —  规则类（无 @Test）
    ├── AppDispatchersRule.kt
    ├── SingletonResetRule.kt
    ├── TempExternalStorageRule.kt
    └── RoborazziMode.kt

app/src/androidTest/java/.../ExampleInstrumentedTest.kt   1 占位（断言包名）
```

**各层分类（按运行期是否需 Android 框架）：**

| 层 | 测试类 | 数量 | 典型命令 |
|---|---|---|---|
| 纯 JVM（无 Robolectric） | TagData、TagDataJson、FilterEngine、TagSortOperations、AlbumMembership、AlbumLoadManager、TagRecycleArchiver、AvatarCache、CloudUploader、Pinyin×2、Example | **12 类 / 139 用例** | 全在 `testDebugUnitTest` 里 |
| Robolectric（不含 Compose） | FrameworkSmoke、Config、Preferences、Migration、TagDao、WatermarkDao、TagFileManager、TagGroupFileManager、TagRecycleManager、MediaManagerQuery、MediaStoreCompat | 11 类 | 同上 |
| Compose + Robolectric | DeleteConfirmDialog、GridColumnSizeDialog、StableScreensScreenshot | 3 类 | 同上 |
| 合计 | — | **26 类 / 253 用例**（Robolectric 侧共 114） | — |

## 1.7 已知的"能跑但要注意"

1. **`mockk` 声明了但零使用** —— 真要用时不用改构建脚本，直接 import 即可。
2. **`espresso` 声明了但零使用** —— 同理，但目前没有任何 instrumented UI 测试。
3. **Roborazzi 刻意不装 Gradle 插件** —— 所以没有 `recordRoborazziDebug` 之类的 task，录制靠环境变量。
4. **截图基线目录不能叫 `screenshot*`** —— `.gitignore` 会连目录一起吞掉。现状用 `app/src/test/roborazzi-baselines/`，测试包名用 `visual` 而非 `screenshot`。
5. **`./gradlew test` 会挂** —— 因为它同时跑 release 变体，而 schema 只在 debug assets 里。**永远用 `testDebugUnitTest`**。

---

# 二、界面地图与锚点元素

> 本节是 `docs/debug_map.md` 的**浓缩版 + 测试层映射**。完整锚点表、12 个分区的细节、45 张截图索引请直接查原文。
> 界面编号与 `debug_map.md` §1 完全一致，便于交叉引用。

## 2.1 全局约束（写任何 UI 测试前先读）

| 事实 | 影响 |
|---|---|
| **纯 Compose，单 Activity + 自研 `Screen` 状态机**（`Screen.kt:6` / `ScreenManager.kt:37`） | 无 Navigation-Compose / NavGraph / Fragment / deep link，跳屏只能点 UI |
| **全仓 0 处 `testTag`，0 处 `testTagsAsResourceId`** | Compose 测试**只能用 `onNodeWithText` / `onNodeWithContentDescription`**；instrumentation 侧同理 |
| 只有 PhotoViewer / WatermarkPreview / ImagePicker 是 XML Activity | 只有这 3 屏有 `R.id.*` 可用 |
| 无登录门禁、无 onboarding、无 splash | 界面可直接到达 |
| `MANAGE_EXTERNAL_STORAGE` 缺失会让 MainActivity 每次 RESUMED 跳系统设置页 | 实机自动化必须先 `appops set ... allow`（详见 §3） |
| 大量文案硬编码在 Kotlin 里（只有信息面板走 `strings.xml`） | 文本锚点稳定，但改动文案会同时打断测试 |

## 2.2 界面清单 × 应属测试层 × 现有覆盖

> **列说明**：`应属层` = 从测试成本/收益看最合适的那一层；`现有` = 项目里**今天**到底有没有测到。
> 判定口径：**没有直接测到该界面的交互/状态**，一律算"无"——哪怕底层 manager 有单测。

### Activity（4 可见 + 1 debug）

| # | 界面 | 应属层 | 现有覆盖 | 缺口 |
|---|---|---|---|---|
| 1 | MainActivity 宿主 | 跨界面流程 → 手动无人调试 | **无** | TODO |
| 2 | PhotoViewerActivity | 真实交互 → Espresso（XML 布局） | **无** | TODO |
| 3 | WatermarkPreviewActivity | 真实交互 → Espresso | **无** | TODO |
| 4 | ImagePickerActivity | 真实交互 → Espresso | **无** | TODO |
| 5 | IdentityProbeActivity（debug 无 UI） | 不需要 | — | — |

### Compose 一级屏（Screen 状态机）

| # | 界面 | 应属层 | 现有覆盖 | 缺口 |
|---|---|---|---|---|
| 6 | Albums 相册列表 | ViewModel/State → 单测 + Robolectric；交互 → Compose Test | **无**（`AlbumLoadManagerTest`/`AlbumMembershipTest` 只覆盖数据层，不覆盖界面） | TODO |
| 7 | AlbumDetail 相册详情 | 同上 + Compose Test | **无** | TODO |
| 8 | Settings 设置 | Compose Test；偏好读写已有单测 | 界面**无**（`PreferencesManagerTest` 只测存储） | TODO（界面） |
| 9 | About 关于 | Compose Test（静态页，成本低收益低） | **无** | TODO（低优先） |
| 10 | AlbumEdit 分类相册编辑 | Compose Test | **无** | TODO |

### 全屏覆盖层

| # | 界面 | 应属层 | 现有覆盖 | 缺口 |
|---|---|---|---|---|
| 11 | 标签管理抽屉 | Compose Test | **无**（`TagFileManagerTest`/`TagSortOperationsTest` 只覆盖数据层） | TODO |
| 12 | SubTagAlbumScreen | Compose Test | **无** | TODO |
| 13 | TagVirtualAlbumScreen | Compose Test | **无** | TODO |
| 14 | AlbumSelectionScreen | Compose Test | **无** | TODO |
| 15 | TagSelectionScreen | Compose Test | **无** | TODO |
| 16 | TagSelectionGridScreen | Compose Test | **无** | TODO |

### 顶栏菜单 / 多选态

| # | 界面 | 应属层 | 现有覆盖 | 缺口 |
|---|---|---|---|---|
| 17 | 排序菜单 | Compose Test | **无**（`TagSortOperationsTest` 测排序算法，不测菜单） | TODO |
| 18 | 更多菜单 | Compose Test | **无** | TODO |
| 19 | 相册列表多选态 | Compose Test | **无** | TODO |
| 20 | 详情多选底栏 + 二级操作栏 | Compose Test | **无** | TODO |
| 21 | PhotoViewer 图片信息面板 | Espresso | **无** | TODO |

### 对话框（25 个）

| # | 界面 | 应属层 | 现有覆盖 | 缺口 |
|---|---|---|---|---|
| 22 | 创建新文件夹 | Compose Test | **无** | TODO |
| 23 | 重命名相册 | Compose Test | **无** | TODO |
| 24 | **确认删除** | Compose Test | ✅ **`DeleteConfirmDialogTest` 4 用例** | 已覆盖 |
| 25 | 确认添加私有相册 | Compose Test | **无** | TODO |
| 26 | 选择操作（移动/复制） | Compose Test | **无** | TODO |
| 27 | 处理中进度 | Compose Test | **无** | TODO |
| 28 | 调整网格列数（Picker 版） | Compose Test | ✅ **`GridColumnSizeDialogTest` 4 用例**（边界 2–8 已测） | 已覆盖 |
| 29 | 调整网格列数（Slider 版） | Compose Test | **无**（与 #28 是两个实现） | TODO |
| 30 | 安全模式说明 | Compose Test | **无** | TODO |
| 31 | 重命名标签 | Compose Test | **无** | TODO |
| 32 | 删除标签（实为 Snackbar） | Compose Test | **无** | TODO |
| 33 | 添加引用 | Compose Test | **无** | TODO |
| 34 | 引用标签排序 | — | ❌ **死代码，不可达** | 不测 |
| 35 | 重置标签状态（直接执行） | 逻辑 → 单测 | **无** | TODO |
| 36 | 新建标签组 | Compose Test | **无** | TODO |
| 37 | 编辑标签组 | Compose Test | **无** | TODO |
| 38 | 标签组管理帮助 | Compose Test（静态） | **无** | TODO（低优先） |
| 39 | 创建标签教程 | Compose Test | **无** | TODO（低优先） |
| 40 | 放弃更改？ | Compose Test | **无** | TODO |
| 41 | 更新图片时间 | Compose Test | **无** | TODO |
| 42 | 选择水印预设 | Compose Test | **无** | TODO |
| 43 | 创建/编辑水印预设 | Compose Test | **无** | TODO |
| 44 | 选择保存方式 | Compose Test | **无** | TODO |
| 45 | 确认覆盖 | Compose Test | **无** | TODO |
| 46 | 标签数据迁移（未接线） | — | ❌ 不可达 | 不测 |

**界面覆盖统计**：46 个界面单元中，**2 个有界面级测试**（#24、#28，共 8 个用例），2 个不可达，其余 42 个为 TODO。

## 2.3 锚点速查（写测试时直接抄）

| 界面 | Compose 测试可用锚点 |
|---|---|
| 首页 | `onNodeWithContentDescription("选择"/"排序"/"更多"/"添加"/"标签抽屉"/"创建新相册")`；文本 `YuMoBox` / `主要相册` / `我的相册` |
| 排序菜单 | 文本 `按名称排序` / `按修改时间排序` / `按图片数量排序` / `排序方向` |
| 更多菜单 | 文本 `网格列数` / `安全模式` / `刷新` / `设置` / `关于` |
| 多选态 | 文本 `已选择 N 项` / `取消` / `全选`；desc `删除`/`重命名`/`设为私密`/`分享`/`添加到`/`编辑标签`/`更多` |
| 详情 | desc `返回`/`选择`/`排序`/`更多`/`标签管理`；空态文本 `这里空荡荡的` |
| 设置 | 分区文本 `连接到Microsoft` / `设置云端镜像` / `外观主题` / `随机排序` / `像素画兼容` / `标签回收站`；desc `返回` |
| 关于 | 文本 `轻量本地图片管理` / `作者与项目` / `隐私与数据` / `声明` |
| 标签抽屉 | 文本 `标签管理` / `未分组` / `未分类` / `暂无标签` / `搜索标签…`；desc `重置标签状态`/`新建标签组`/`展开管理`/`创建标签` |
| 覆盖层 | 文本 `选择目标相册` / `选择标签` / `暂无图片` / `暂无子标签`；desc `返回`/`关闭`/`进入虚拟相册` |
| PhotoViewer | `R.id.image_counter`（`1/50`）、`R.id.btn_info`（desc `图片信息`）、`R.id.pager` |
| WatermarkPreview | `R.id.sync_button` / `prev_button` / `next_button` / `close_button` / `confirm_button`（文本 `应用到所有选中图片`） |
| ImagePicker | 文本 `选择图片` / `主要相册` / `我的相册` |

> 完整版（含每个对话框的标题/按钮文案、坐标参考）见 `debug_map.md` §4。

## 2.4 已覆盖数据层 vs 未覆盖界面层（最容易误判的地方）

| 底层已有单测 | 对应的界面 | 界面是否被覆盖 |
|---|---|---|
| `TagFileManagerTest`（14）/ `TagSortOperationsTest`（15） | 标签抽屉、子标签相册、虚拟相册、选择标签 | ❌ 全部无 |
| `FilterEngineTest`（13） | 标签过滤（详情页过滤提示） | ❌ 无 |
| `AlbumMembershipTest`（18）/ `AlbumLoadManagerTest`（5） | 首页相册卡、详情页 | ❌ 无 |
| `CloudUploaderTest`（28）/ `AvatarCacheTest`（3） | 设置页云同步分区、头像 | ❌ 无 |
| `PreferencesManagerTest`（15）/ `ConfigManagerTest`（10） | 设置页所有开关 | ❌ 无 |

> **判断口诀**：数据层测了 ≠ 界面测了。点按钮有没有接对回调、状态有没有正确反映到 UI，这些只有 Compose/Espresso 测试能覆盖。

---

# 三、无人调试 SOP 与卡住判定

> 本节沿用 `debug_map.md` §5，补充**测试视角**的用法。

## 3.1 观察-操作-再观察闭环

```
dump（uiautomator）→ 取带 content-desc/text 的节点 bounds 中心点 → tap
    → 重新 dump → 断言：旧锚点消失 AND 新锚点出现
```

四条硬规则：

1. **每次 tap 后必须重新 dump**，不能连点。异步加载（相册扫描、水印生成、Room 查询）有延迟，`sleep 1~3`。
2. **坐标必须来自 dump 的 `bounds` 中心点**，不要目测截图（Read 显示的是缩略图）。
3. **文本匹配用精确相等**。`排序` 既是顶栏 desc 又是菜单标题；`更多` 在顶栏和底栏都有。
4. 页面真的变了的判据 = **旧屏唯一锚点消失 且 新屏唯一锚点出现**。

## 3.2 卡住判定（命中任一 → 暂停报告）

| # | 判据 | 检查命令 |
|---|---|---|
| 1 | 连续 2 次 dump 完全一致（排除时间/坐标文本）且点击无效 | `diff` 两次 dump |
| 2 | ANR / Crash | `adb logcat -d \| grep -E "FATAL EXCEPTION\|ANR in"` |
| 3 | 被弹回登录页 / 系统设置页 / 桌面 | `dumpsys window \| grep mCurrentFocus` |
| 4 | 前台 Activity 不是目标 | 同上 |

## 3.3 黑名单动作

- 任何**删除**确认按钮：`确认删除`→`删除`、`清空全部`
- `确认覆盖`（不可撤销改原图）
- 系统权限弹窗的「允许」、账号登录/注销、支付
- 抽屉右上角 desc `重置标签状态`（**直接执行，不弹框**，会立刻清掉筛选态）
- 语义不明的图标（宁可换路，别猜坐标）

## 3.4 MCP 语义 → adb 等价命令

| MCP 动作 | adb 命令 |
|---|---|
| screenshot | `adb exec-out screencap -p > shot.png`（别用 PowerShell `>`，会损坏 PNG） |
| describe_ui / dump_ui | `adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml` |
| get_app_state | `adb shell dumpsys window \| grep mCurrentFocus` |
| logcat | `adb logcat -d -t 200` |
| list_elements_on_screen | 解析 dump：`text=` / `content-desc=` / `bounds=` |
| click | `adb shell input tap X Y` |
| swipe | `adb shell input swipe X1 Y1 X2 Y2 300` |
| launch_app | `adb shell am start -W -n <pkg>/com.example.yumoflatimagemanager.MainActivity` |
| terminate_app | `adb shell am force-stop <pkg>` |
| press_key | `adb shell input keyevent 4`（BACK）/ 66（ENTER）/ 3（HOME） |
| type_text | `adb shell input text "abc"`（中文有坑，见 §3.5） |

## 3.5 实机自动化必须知道的 6 个坑（本次探索实测）

1. **`am start -n <pkg>/.MainActivity` 报 Error type 3** → 必须写全类名 `com.example.yumoflatimagemanager.MainActivity`（包名带 `.debug` 后缀，类名不带）。
2. **模拟器要用 `-gpu swiftshader_indirect`**（即 `REDACTED_SHORTCUT`）。默认 GPU 模式会自行退出，连带丢失 appops 授权与 `/sdcard` 数据。
3. **appops 授权不跨模拟器重启持久** → 每次重启后重跑 §3.6。
4. **首次进 PhotoViewer 弹系统「目前处于全屏模式」** → 先点 `知道了`，否则挡住「图片信息」按钮。
5. **`input text` 会被 Gboard 拼音组合区吞掉** → 补 `input keyevent 66` 提交；或长按空格切 Alphabet。**已实测：不提交直接点「确定」，相册名会变成空/`n`。**
6. **标签左滑删除没有确认框** → 滑完立刻删，只给 `已删除 X` + `撤回` Snackbar。误滑 = 直接丢数据。

## 3.6 环境准备（最小可跑集）

```bash
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
ACT=com.example.yumoflatimagemanager.MainActivity

$ADB wait-for-device                      # 用快捷方式启动的 AVD
$ADB install -r app/build/outputs/apk/debug/app-debug.apk
$ADB shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow     # 必须，否则跳系统设置页
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do
  $ADB shell pm grant $PKG android.permission.$p
done
$ADB shell settings put system accelerometer_rotation 0
$ADB shell settings put system user_rotation 0
$ADB shell cmd uimode night no
$ADB shell settings put global window_animation_scale 0
$ADB shell settings put global transition_animation_scale 0
$ADB shell settings put global animator_duration_scale 0
$ADB shell am force-stop $PKG
$ADB shell am start -W -n $PKG/$ACT
```

造数据：首页点 desc `生成测试相册` → 选 `50 张` → 等 8–12 秒。
清理：`$ADB shell rm -rf /sdcard/Pictures/DebugAlbum_*` + 重启 app。

## 3.7 什么时候该写测试、什么时候该手动调试

| 现象 | 优先手段 | 理由 |
|---|---|---|
| 纯函数算错（排序/筛选/拼音/JSON） | **纯 JVM 单测** | 秒级、无设备、可断言全部边界 |
| Room 迁移、文件持久化 | **Robolectric** | JVM 上跑真 SQLite/真文件，成本低 |
| 单个对话框/小部件的交互与状态 | **Compose Test + Robolectric** | `createComposeRule` 无需设备，`onNodeWithText` 直接断言 |
| 跨屏流程（列表→详情→多选→移动） | **手动无人调试（SOP §3.1）** | 单个 Compose 测试撑不起整条链路，Maestro 项目未引入 |
| 涉及真实 MediaStore/权限/系统弹窗 | **手动无人调试** | Robolectric 模拟不出来的系统行为 |
| 视觉回归 | **Roborazzi**（仅限内容确定的叶子组件） | 有动画/异步/字体差异的会假失败 |

> **ADR 0022 的立场仍然有效**：新逻辑优先纯 JVM，只有真正耦合 Android 框架的才用 Robolectric。不要为了覆盖率把所有东西都塞进 Robolectric。
>
> **ADR 0009 的红线**：Robolectric 跑在 JVM、不走 R8，**不能替代 release 冒烟**。「老档案 + release 包」的手动冒烟继续保留。

---

# 四、覆盖度缺口清单

## 4.1 总览

| 维度 | 有 | 缺 |
|---|---|---|
| 数据/文件/DB 层 | ✅ 覆盖较好（26 类 253 用例） | — |
| ViewModel / State 层 | ❌ **零** | MainViewModel（纯转发）、TagViewModelNew、各 `feature/*/manager/*` 的状态机 |
| 界面交互层 | ⚠️ 仅 2 个叶子对话框（8 用例） | **44 个界面单元** |
| 跨界面流程 | ❌ 零 | 全部 |
| instrumentation | ❌ 仅 1 个占位 | 全部 |

## 4.2 缺口分级（按"值不值得补"排序）

### P0 — 高危且可低成本补（建议优先）

| 缺口 | 应属层 | 理由 |
|---|---|---|
| `ScreenManager.handleBackPress()` 状态机 | **纯 JVM 单测** | 纯逻辑、零依赖，却决定返回键行为；目前 0 测试 |
| `AlbumPrivacyManager.toggleSelectedAlbumsPrivacy()` | 单测（需 mock 文件系统） | 「设为私密」涉及移动文件，写错会丢数据 |
| `DeleteOperations` / `CopyMoveOperations` | 单测 + Robolectric | 删除/移动的幂等与失败回滚 |
| 各 `feature/*/manager/*` 的公开状态机 | 单测 | MainViewModel 只是转发目录，真逻辑在这些 manager，目前零覆盖 |
| `TagSelectionScreen` / `TagVirtualAlbumScreen` 的核心交互 | Compose Test | 标签体系是项目核心，界面零覆盖 |

### P1 — 界面覆盖（成本中等）

| 缺口 | 应属层 |
|---|---|
| 标签抽屉（#11）及其 6 个子入口 | Compose Test |
| 详情多选底栏 / 二级操作栏（#20） | Compose Test |
| 排序菜单 / 更多菜单（#17、#18） | Compose Test |
| 创建相册 / 重命名 / 移动复制 / 更新图片时间（#22、#23、#26、#41） | Compose Test |
| 水印链路 4 个对话框（#42–#45） | Compose Test |
| 设置页各分区（#8） | Compose Test |
| PhotoViewer / WatermarkPreview / ImagePicker（#2、#3、#4） | Espresso（已声明依赖但零使用） |

### P2 — 低优先或不宜自动化

| 缺口 | 理由 |
|---|---|
| About / 标签组帮助 / 创建标签教程（#9、#38、#39） | 静态文案页，收益低 |
| 处理中进度（#27） | 时序相关，Robolectric 下难稳定 |
| 跨界面长链路 | 用 §3 SOP 手动无人调试更划算 |
| `引用标签排序`（#34）/ `标签数据迁移`（#46） | 死代码，不应投入 |

## 4.3 具体 TODO 清单（可直接开工的粒度）

**A. 纯 JVM 单测（无设备、无 Robolectric，最快见效）**

- [ ] `ScreenManagerTest`：5 个 navigate 方法 + `handleBackPress` 在 5 种 Screen 下的行为
- [ ] `DragScrollThumb` 的滚动比例换算（若为纯函数）
- [ ] 补齐 `mockk` 的实际使用（当前声明后零使用，写 manager 测试时会用到）

**B. Robolectric**

- [ ] `SecureModeManager` 的子文件夹扫描与同化（现仅 `MediaManagerQueryTest` 顺带引用）
- [ ] `MediaContentManager` 的相册归类（`MediaManagerQueryTest` 只测了查询）
- [ ] `TagStatisticsManager` 的统计口径（内容哈希计数）

**C. Compose Test（Robolectric 下，`createComposeRule`）**

- [ ] `CreateAlbumDialogTest`（参照 `DeleteConfirmDialogTest` 的写法）
- [ ] `RenameAlbumDialogTest`（含空名/同名错误分支，源码里有校验）
- [ ] `MoveCopyDialogTest`（移动/复制/取消三个回调）
- [ ] `PrivateAlbumConfirmDialogTest`（含子文件夹列表渲染）
- [ ] `UpdateImageTimeDialogTest`
- [ ] `WatermarkPresetDialogTest` / `WatermarkSaveOptionDialogTest`
- [ ] `TagSelectionScreen` 的勾选/移除/确定

**D. Roborazzi 基线（仅叶子组件）**

- [ ] 上述新增对话框可顺带加基线（内容确定、无异步）

**E. 结构性缺口（需要先补基建）**

- [ ] **MainViewModel / 各 manager 的状态机测试**：项目无 DI，manager 由 `MainComponents` 装配。需要在 `testutil` 里加一个"轻量组件装配"辅助，或对 manager 做单例注入。这是 P0 里成本最高的一项。
- [ ] **instrumentation 测试**：目前 `androidTest` 只有一个占位。若真要跑 `connectedAndroidTest`，先得写至少一个真实用例，否则这条 Gradle 入口没有意义。

## 4.4 覆盖缺口计数

| 分类 | 数量 |
|---|---|
| 界面单元总数（`debug_map.md` §1） | **46** |
| 有界面级测试 | **2**（#24 确认删除、#28 网格列数 Picker 版） |
| 不可达（死代码） | **2**（#34 引用排序、#46 迁移） |
| **界面覆盖缺口** | **42** |
| 状态机/manager 层缺口 | **≥6**（ScreenManager、AlbumPrivacy、DeleteOps、CopyMove、TagStats、MediaContent） |
| 跨界面流程缺口 | **全部**（列表→详情→多选→移动/水印/标签 各条链路） |
| **合计覆盖缺口** | **≥48** |

> 口径说明：界面缺口按 `debug_map.md` 的 46 个单元计数（46 − 2 已测 − 2 不可达 = 42）。
> manager 层按 §4.2 P0 里点名的 6 个计。跨界面流程不单独计数（避免与界面缺口重复）。

---

# 附录 A · 一页速查

```bash
# 跑全部单元测试（主力）
CI=1 ./run-tests.bat

# 只跑某个类
./gradlew :app:testDebugUnitTest --tests "*TagFileManager*"

# 重录截图基线
ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*StableScreensScreenshotTest"

# 只编译测试代码（快速查语法）
./gradlew :app:compileDebugUnitTestKotlin

# 报告位置
app/build/reports/tests/testDebugUnitTest/index.html
app/build/test-results/testDebugUnitTest/*.xml
```

**不要用**：`./gradlew test`、`./gradlew testReleaseUnitTest`（schema 不在 release assets，必挂）。

# 附录 B · 关键文件索引

| 主题 | 文件 |
|---|---|
| 测试依赖 | `app/build.gradle.kts:196-224` |
| testOptions / add-opens | `app/build.gradle.kts:90-125` |
| Room schema 挂载 | `app/build.gradle.kts:146` |
| 版本号 | `gradle/libs.versions.toml:6-18, 43-89` |
| 测试运行脚本 | `run-tests.bat` |
| Robolectric 全局配置 | `app/src/test/resources/robolectric.properties` |
| 测试 Application | `app/src/test/java/.../TestApplication.kt` |
| 测试规则集 | `app/src/test/java/.../testutil/` |
| 截图基线 | `app/src/test/roborazzi-baselines/` |
| Room schema | `app/schemas/*/1..13.json` |
| 测试分层决策 | `docs/adr/0029-testing-layers-robolectric-host-tests.md` |
| 界面入口地图 | `docs/debug_map.md` |
