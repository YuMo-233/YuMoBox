# 0029 — 测试分层落地：Robolectric 宿主测试补 ADR 0022 的空白

## Context

截至本 ADR，项目只有 12 个纯 JVM 测试文件（139 个用例，全部 JUnit4 + `org.junit.Assert`），
`app/src/androidTest` 仅 1 个占位测试；`build.gradle.kts` 完全没有 `testOptions` 配置，
也没有 Robolectric / MockK / coroutines-test / room-testing / Compose 测试依赖。

ADR 0022 已确立立场：「纯逻辑用 JVM 单测；水印/文件操作重度依赖 Context 与 MediaStore，
单测性价比低 → 用冒烟」。这条立场留下了四块验证空白：

1. **Room 迁移**——12 个 Migration(1→13)。生产用 `fallbackToDestructiveMigration()`，
   迁移写错会被静默吞成「清库重建」，正是最容易毁掉老用户标签数据、又最难发现的路径。
2. **文件持久化层**——`ConfigManager` / `TagFileManager` / `TagGroupFileManager` /
   `TagRecycleManager` / `PreferencesManager`。这些是标签的真实存储，「防覆盖」语义一旦失效就静默丢配置。
3. **MediaStore 查询**——`MediaManager` 的「Cursor → ImageItem」映射与「无归属记录跳过」铁律。
4. **Compose 界面**——77 个 UI 文件，交互与视觉回归零覆盖。

架构约束使这些模块此前难测：无 DI（`object` 单例 + 双检锁单例 + 静态 `AppApplication.appContext`），
硬编码 `Dispatchers.IO/Main` 遍布（176/84 处），`AppApplication.onCreate` 会启动前台服务与注册 WorkManager。

同时必须守住的既有红线：
- **ADR 0017 / 0018**：配置缓存与增量编译不得被破坏，禁止往配置阶段引入易变值。
- **ADR 0009**：Robolectric 跑在 JVM、不走 R8，**不能替代 release 冒烟**；「老档案 + release 包」的手动冒烟继续保留。

## Decision

### 1. 三层测试，是对 ADR 0022 的延伸而非推翻

| 层 | 工具 | 覆盖面 |
|---|---|---|
| 纯 JVM 单测 | JUnit4 | 纯逻辑（排序、筛选、拼音、JSON 往返）——已有，保留 |
| Robolectric 宿主测试 | Robolectric 4.17 + MockK + Truth + Turbine | Room/文件/MediaStore/Compose 交互——本 ADR 新增 |
| 回归基线 | Roborazzi | 少数稳定界面的像素快照——本 ADR 新增 |

ADR 0022 说这些模块「性价比低」是因为当时只能靠真机冒烟（instrumentation 慢、需设备）。
Robolectric 把这块的性价比抬起来了：跑在 JVM、无设备、进 `testDebugUnitTest` 一条命令。
守卫原则仍沿用 ADR 0022 的精神：**新逻辑优先纯 JVM，只有真正耦合 Android 框架的才用 Robolectric**。

### 2. 仅切运行时 JDK 21，编译目标仍是 11

Robolectric 4.17 跑 Android 16（SDK 36）要求运行测试的 JVM 是 JDK 21（SDK 36 的框架 jar 由 JDK 21 编译）。
在**用户级** `~/.gradle/gradle.properties` 设 `org.gradle.java.home` 指向 JDK 21，一处生效覆盖 Gradle daemon / Kotlin daemon / KSP / 测试 JVM（不写进仓库的 `gradle.properties`：本机路径不入库）。

**不改** `compileOptions`（JavaVersion.VERSION_11）与 `kotlinOptions.jvmTarget = "11"`：
JDK 是「用谁编译」，jvmTarget 是「产出什么字节码」。已实测切 JDK 21 后 class 仍为 major 55、APK 大小不变。

**不用 `jvmToolchain(21)`**：它会把编译目标也拉到 21，与现有 11 冲突。

### 3. 测试接缝：四类，全部零行为变化

统一命名 `xxxForTest()`、可见性 `@VisibleForTesting internal`（`src/test` 对 `main` 的 `internal` 可见；
release R8 会删除无调用者的它们）。生产路径的默认值、调用点全部不变。

| 接缝 | 位置 | 作用 |
|---|---|---|
| appContext 可注入 | `AppApplication.setAppContextForTest()` | 让 TestApplication 能指向 Robolectric 环境，同时保持 6 个生产调用点与 `private set` 不变 |
| 可替换 Application | `app/src/test/.../TestApplication.kt` + `robolectric.properties` | 不继承 AppApplication，避免触发前台服务 / WorkManager 注册 |
| Dispatcher 注入 | `common/AppDispatchers.kt` | 默认即真实 `Dispatchers`，测试可替换为 TestDispatcher |
| 单例 reset | `AppDatabase` / `PreferencesManager` / `TagFileManager` / `TagGroupFileManager` 的 `resetForTest()` | 清内存态，防跨用例串味；`TagRecycleManager` 无内存缓存故不加 |

`AppDatabase` 另加 `internal val ALL_MIGRATIONS`（getter 形式，避免 companion 初始化顺序问题），
让生产 `addMigrations(...)` 与迁移测试共用同一份迁移清单。

### 4. Room 迁移用 MigrationTestHelper + 已导出 schema

`MigrationTestHelper` 从 assets 读 schema json。AGP 8.13 的单元测试**不合并 test 源集 assets**
（`generateDebugUnitTestAssets` 是空任务，实测），它读对应变体的合并 assets，故 schema 挂 **debug 源集**：
`sourceSets.getByName("debug").assets.srcDir("$projectDir/schemas")`（只进 debug，不进 release 包）。

对 `startVersion in 1..12` 各跑 `createDatabase(v).close()` → `runMigrationsAndValidate(13, validate=true, *ALL_MIGRATIONS)`，
逐字段与 13.json 比对，任何一版迁移写错立即显式失败（绕开生产的 fallback 掩盖）。

DAO 测试用 `Room.inMemoryDatabaseBuilder(...).allowMainThreadQueries()` 自建实例，
**不走** `AppDatabase.get()` 单例，天然隔离、不写 `yumo_box.db`。

### 5. android-all 走阿里云镜像

Robolectric 运行期下载框架 jar，`testOptions.unitTests.all` 里设
`robolectric.dependency.repo.url = https://maven.aliyun.com/repository/central`（与项目仓库策略一致）。
已核实该镜像有 `android-all-instrumented:16-*` 与 `nativeruntime-dist-compat`（Roborazzi NATIVE 模式需要）。

### 6. 不引入 Roborazzi Gradle 插件

插件会注册 `record/verify` 任务并往 unit test task 注入 systemProperty，触碰 ADR 0017/0018 的配置缓存红线。
改为**只加三个库依赖**，录制/校验模式由测试侧读环境变量 `ROBORAZZI_RECORD` 决定，Gradle 侧零新增配置项。
基线用显式 `File` 指定输出路径，落在 `app/src/test/roborazzi-baselines/`
（不能是 screenshots 目录——`.gitignore` 的 `screenshot*` 会吞掉它，导致基线不入库、比对恒失败）。
**同理，截图测试类所在的包也不能叫 `screenshot`**（本 ADR 落地时踩过：测试类放进 `.../screenshot/` 包被 `screenshot*` 连目录忽略，整个测试类没进提交、dv4 少了 2 个用例）；现用包名 `.../visual/`。

### 7. 边界：Robolectric 不替代 release 冒烟

Robolectric 跑在 JVM、不走 R8，因此测不到「R8 收缩/混淆导致的行为差异」（ADR 0009 的真实事故正是这一类）。
「老档案 + release 包」的手动冒烟继续保留，作为发布前必跑项。

### 8. 测试风格沿用既有约定

反引号中文方法名 + 类顶 KDoc 引用 ADR 编号 + `// ===== 分区 =====` 注释。

## Considered Options

- **用 instrumentation（androidTest）代替 Robolectric**：拒绝。需设备/模拟器、慢，与 ADR 0017 对构建时间的敏感相冲。
- **引入 Hilt/Koin 做 DI**：拒绝。大幅重构、背离现有手动组合根与 ADR 0023 方向；本方案的四类接缝已够用。
- **不设接缝、只写纯 JVM**：拒绝。覆盖不到文件层/MediaStore/Compose 这几块真实风险区。
- **`jvmToolchain(21)`**：拒绝。会把编译目标拉到 21，与现有 `jvmTarget 11` 冲突。
- **应用 Roborazzi Gradle 插件**：拒绝。任务/systemProperty 注入触碰配置缓存红线。
- **全量替换 260 处 Dispatchers 调用**：拒绝。高噪声 diff、收益低，且首批目标（文件层/MediaManager/叶子组件）根本不依赖协程；登记为后续独立批次。
- **给 AboutScreen 做截图基线**：拒绝。它强依赖 `MainViewModel`（会触发初始化），基线不稳定；改用 viewModel-free 的叶子对话框。

## Consequences

- 构建机需安装 JDK 21，并在用户级 `~/.gradle/gradle.properties` 配置 `org.gradle.java.home`
  （或设 `JAVA_HOME`）。仓库内的 `gradle.properties` 不含本机路径。
  备选：改用 `tasks.withType<Test> { javaLauncher(21) }` 只作用于测试（见本 ADR 第 2 条）。
- 首次跑 Robolectric 测试会下载 android-all（一次性，走阿里云镜像）。
- 测试套件比纯 JVM 慢（Robolectric 需起模拟框架）；用 `--tests` 过滤单类可缩短反馈。
- `resetForTest()` 需随新增内存缓存字段同步维护，否则跨用例串味会以偶发失败的形式出现。
- release 冒烟流程不变（ADR 0009 边界）。
- 首批新增测试覆盖：框架冒烟、Room 迁移(1→13 全链)与 DAO、文件持久化层、MediaStore 查询、Compose 交互、2 张回归基线。
- **本 ADR 落地时抓到一处既有缺陷**：`app/schemas/.../3.json` 是 `4.json` 的完整副本（仅 version 字段不同），
  其 `tag_references` 表多出本应到 v4 才加的 `sortOrder` 列，与 `MIGRATION_3_4` 的 `ADD COLUMN` 冲突；
  已将该 json 修正为「MIGRATION_2_3 真实建表后」的形态。这正是迁移测试要覆盖的静默错误类型。
