# 0017: 构建速度：kapt 迁 KSP + 恢复 Kotlin 增量编译

**Status: accepted**

## 背景

2026-10-18 用户反馈"实时构建时间展示好像拖慢了构建"。实测后发现时间戳只是小角色，真正的病灶在别处。

用户机器：20 逻辑核 / 16GB 内存（构建时可用仅 1.2~3.1GB，模拟器占 1.78GB、Edge 占 1.1GB、Gradle 守护进程 4GB）/ NVMe SSD。

改造前实测（Gradle 8.13 + AGP 8.13.2 + Kotlin 2.0.21 + kapt）：

| 场景 | 耗时 | 主要构成 |
|---|---|---|
| 空构建（同一分钟） | 2s | 仅 `generateBuildStamp` |
| 空构建（跨分钟） | 3s | 时间戳变 → `mergeDebugAssets`→`packageDebug`→`compressDebugAssets` |
| **改一行代码 → debug** | **95~96s**（两次一致）| `compileDebugKotlin` **74.3s** |
| 配置缓存未命中时 | 167s | `compileDebugKotlin` 单任务 167s |
| **release** | **6m27s** | R8 186.3s + `compileReleaseKotlin` 133.9s + **`kaptGenerateStubsReleaseKotlin` 45.5s** |

工程日志里的三条自白：

- `w: Kapt currently doesn't support language version 2.0+. Falling back to 1.9.` —— kapt 把整模块语言版本压回 1.9，K2 编译器被旁路。
- `Kapt support in Moshi Kotlin Code Gen is deprecated and will be removed in 2.0. Please migrate to KSP.`
- `以下选项未被任何处理程序识别: '[room.schemaLocation, kapt.kotlin.generated]'`（虚警：`app/schemas` 下 12 个版本正常导出）

**决定性证据**：构建结束后立刻检查 `app/build/kotlin`，**文件数为 0**——`cacheable/caches-jvm`、`classpath-snapshot`、`local-state` 全部为空。即 Kotlin 增量编译状态从未落盘，每次编译都是全量。根因是 `gradle.properties` 里的 `kotlin.compiler.execution.strategy=in-process`（历史注释说明它是为规避 Windows 下 daemon 临时目录 AccessDenied 而加）。该补丁换来了"能编译"，代价是"永远全量编译"。

## 决定

1. **Room 与 Moshi 的注解处理从 kapt 迁到 KSP**。新增 `com.google.devtools.ksp` 插件（版本 `2.0.21-1.0.28`，与 Kotlin 版本严格配对），`room-compiler` 与 `moshi-kotlin-codegen` 均改由 `ksp(...)` 声明。kapt 插件与 `kapt.use.worker.api=false` 一并移除。Room 的 schema 导出参数从 `javaCompileOptions.annotationProcessorOptions` 改为 `ksp { arg("room.schemaLocation", ...) }`（KSP 不走 javac 选项，沿用旧写法会静默失效）。
2. **`kotlin.compiler.execution.strategy` 由 `in-process` 改回 `daemon`**。已实测不再出现 AccessDenied；若将来复发，应修临时目录权限或杀软排除，**不得退回 in-process**（退回即等于放弃增量编译）。
3. **"真实构建时间"特性保持原样**（用户决定：影响不大不动）。保留 `generateBuildStamp` + assets 注入 + `buildConfigField` 兜底。
   > **已被 ADR 0018 取代（2026-10-18）**：`buildConfigField("BUILD_TIME")` 已移除。实测证明它会打碎 R8 的构建缓存（clean 重建 3m23s → 13s）。
4. **R8 激进优化保持原样**（用户决定：release 非常规动作，包体积优先）。
5. **版本号从 `defaultConfig` 搬到 `AndroidManifest.xml`**（`android:versionCode` / `android:versionName`）。AGP 在 `defaultConfig` 未指定时直接采用合并清单里的值。改版本号不再触碰 `build.gradle.kts`，配置缓存得以复用。

## 关键取舍

- **为什么不先修时间戳**：实测它只值 1~2 秒（跨分钟才触发一次重打包）。真正的 90 秒在编译。把优先级放在编译链上，符合"先量再改"。
- **KSP 而不是"调教师参"**：kapt 的伤害是双重的——45 秒全量生成桩 + 语言版本降级丢掉 K2。调参无法同时消除这两项。
- **分两步迁移（先 Room 后 Moshi）**：Room 的生成物是 DAO 实现，行为边界清晰；Moshi 的生成物决定 JSON 解析语义，牵涉 ADR 0009 的"缺失字段默认值陷阱"，必须单独验证。
- **Moshi KSP 的风险处理方式**：不靠"应该没事"过关。迁移后把 kapt 时代遗留的适配器（`build/generated/source/kapt/`）与 KSP 新产物逐文件对比，**17/17 在归一化后语义完全一致**（差异仅为 `public` 修饰符、省略的 `: Unit` 返回类型、一个无用 import）。ADR 0009 的防线原封不动。
- **不动 `org.gradle.parallel` / `configureondemand`**：单模块项目下二者近乎无效，但移除收益也近乎为零，留着不折腾。

## 实测收益

| 场景 | 改造前 | 改造后 | 变化 |
|---|---|---|---|
| **改一行 → debug**（日常循环） | 95~96s | **40s** | **-58%** |
| 其中 `compileDebugKotlin` | 74.3s（实为全量） | **21.0s**（真增量） | -72% |
| `app/build/kotlin` 缓存文件数 | 0 | 107 | 增量状态恢复 |
| release 单次 | 6m27s | 6m9s | kapt 桩 45.5s → KSP 18.8s；R8 186.3s → 151.5s |
| release 中 `compileReleaseKotlin` | 133.9s | 124.0s | K2 生效（冷编译，提升有限） |

release 提升有限是预期内的：它每次都要全量编译 + R8 全量收缩，增量编译救不了它。大头 R8（151s）用户选择保留。

## 验证清单

- [x] debug / release 构建均通过，无 kapt 任务残留
- [x] KSP 生成适配器数量与 `@JsonClass` 注解一对一（17/17，无遗漏）
- [x] kapt 与 KSP 生成代码归一化后完全一致（ADR 0009 语义未变）
- [x] `app/schemas` 仍正常导出（KSP arg 生效）
- [x] 增量缓存落盘（107 个文件）
- [ ] **真机/模拟器冒烟：老档案 + release 包**（标签数量、按标签筛选、日志无 NPE）——交付包已生成，待用户装机验证
- [ ] 连续多次增量构建耗时稳定性（内存紧张环境下仍有波动）

## 版本号变更的实测成本（2026-10-18，已采纳搬到清单）

用户问："只改个版本号再编译，能压进 10 秒吗？"实测三组：

| 版本号位置 | 耗时 | 构成 |
|---|---|---|
| **`defaultConfig`（现状）** | **140s** | 配置缓存失效重配置 13.8s + `dexBuilderDebug` 66.9s + `compileDebugKotlin` 24.2s + KSP 12.1s |
| `AndroidManifest.xml` | 23s / 57s / 55s（波动大） | `compileDebugKotlin` 21s + KSP 11.5s + dex 3.2s |

**结论：不改结构压不进 10 秒。**

两个原因：
1. 改 `build.gradle.kts` 会打穿配置缓存，每次版本变更都要重配置（约 14s）。
2. **更根本的**：`versionCode` / `versionName` 会被 AGP 写进 `BuildConfig.java`。常量值变化 → `BuildConfig.java` 变动 → `compileDebugKotlin` + `kspDebugKotlin` + dex 全部重跑。搬到清单只能省掉第 1 项，省不掉第 2 项（清单里的版本号同样进入 `BuildConfig`）。

**唯一能进 10 秒档的路**：`buildFeatures.buildConfig = false`，彻底不生成 `BuildConfig.java`。那样版本变更只触动合并清单 + 打包，预计 5~8 秒。代价是改造 3 处调用点：
- `DebugEnv.isDebug = BuildConfig.DEBUG` → 需改为运行时 `ApplicationInfo.FLAG_DEBUGGABLE`（涉及初始化时机）
- `AboutScreen` 的 `?: BuildConfig.BUILD_TIME` 兜底 → 改为固定文案
- `PhotoViewerActivity` 的 `BuildConfig.DEBUG` 判断 → 同上

**决定**：采纳搬到清单（约 140s → 55s）。**不**采用 `buildConfig=false` 方案——它需要把 `DebugEnv` 的 debug 判定从编译期常量改成运行时 `ApplicationInfo.FLAG_DEBUGGABLE`，引入初始化时机风险，而版本号变更是低频动作，不值得。

**副作用核查（已逐项验证）**：
- AGP 正确采用清单版本：合并清单与 `aapt2 dump badging` 均为 `versionCode=44 / versionName=0.6.1`（debug 与 release 双分支）
- 无任何"版本未设置/回退默认值"告警（构建日志中 version 相关行数为 0）
- 工程内无其它版本号消费方：`build-release.bat`、各 `.kts`、应用源码均不读 `versionCode`/`versionName`（源码只用到 `BuildConfig.DEBUG` 与 `BuildConfig.BUILD_TIME`）
- `BuildConfig.VERSION_CODE` 仍由 AGP 按清单值生成，行为不变
- 配置缓存命中（`Configuration cache entry reused`）
- 唯一约束：今后改版本号请改 `AndroidManifest.xml`，不要再往 `defaultConfig` 里加回 `versionCode`（会同时打穿配置缓存与增量编译）。`build.gradle.kts` 里已留注释指向清单。

## 遗留观察

- 构建机内存长期吃紧（占用 92%），R8 与"从构建缓存恢复"的任务都出现过异常耗时（解包 26~38s）。同一份代码在腾出 2GB 内存后应当更快，此项未量化。
- `MainViewModel.kt` 4641 行、`PhotoViewerActivity.kt` 2753 行，单文件体量会放大增量编译的抖动。
- 配置缓存未命中时 `buildConfigField("BUILD_TIME")` 会产出新时间戳 → `BuildConfig.java` 变动 → 触发全量重编（实测 167s）。目前只在切换命令/改脚本时触发，暂不处理；若将来频繁切换构建命令，应把 `BUILD_TIME` 换成固定占位串。
  > **已由 ADR 0018 处理（2026-10-18）**：该常量已整体移除，不只是换固定串。原因是它同时打碎 `compileReleaseKotlin` 与 `minifyReleaseWithR8` 的构建缓存。
