# 测试框架与运行方式 · 无人调试手册

> 模块范围：跨模块的测试基建 —— 三层测试、Gradle 入口、run-tests.bat、测试规则集、截图基线、已知坑。
> 基线：探索采样自 debug 0.6.4 (versionCode 44) ｜ 实盘盘点 2026-11-09。
> 本文件只给全局入口与公共规则，不重复单模块用例（各模块自己的缺口见对应 `*_debug.md`）。

---

## 1. 无头运行与判定

### 1.1 入口

| 用途 | 入口 | 成功标志 |
|---|---|---|
| 全量单测（人用） | `run-tests.bat` | 退出码 0 |
| 全量单测（AI/CI） | `CI=1 ./run-tests.bat` | 退出码 0 |
| 单类过滤 | `./gradlew :app:testDebugUnitTest --tests "*X*"` | `BUILD SUCCESSFUL` |
| 只编译测试查语法 | `./gradlew :app:compileDebugUnitTestKotlin` | `BUILD SUCCESSFUL` |
| 重录截图基线 | `ROBORAZZI_RECORD=true ./gradlew :app:testDebugUnitTest --tests "*StableScreensScreenshotTest"` | 基线 PNG 更新 |
| 报告 | `app/build/reports/tests/testDebugUnitTest/index.html` | 用例统计页 |
| 结果 XML | `app/build/test-results/testDebugUnitTest/*.xml` | 失败条目 |

**`run-tests.bat` 参数速查**：
```
run-tests.bat                    全量
run-tests.bat -Record            重录 Roborazzi 基线
run-tests.bat -Filter FooTest    只跑类名匹配
run-tests.bat -Summary           失败后列 case
set CI=1 && run-tests.bat        无头（AI/CI 用，纯文本 + 退出码，绝不 pause）
```

### 1.2 无人化流程
1. **前置**：确认 JDK 为 21；首次跑会下载 Robolectric android-all jar（走阿里云镜像）。
2. **无头执行**：`CI=1 ./run-tests.bat`；只跑某类用 `CI=1 ./run-tests.bat -Filter "*Tag*"`。
3. **判定**：退出码 0 = 全绿；非 0 时读结果 XML 或加 `-Summary` 列失败 case。
4. **排查**：单个失败加 `--info` 看堆栈；只验证语法先跑 `compileDebugUnitTestKotlin`（秒级）。
5. **卡住判定**：① 卡在下载依赖 → 检查网络/镜像，不要盲重试；② 报 `--add-opens` 相关 → 确认 JDK 21 且 jvmArgs 完整；③ 迁移测试报找不到 schema → 确认跑的是 `testDebugUnitTest`（非 release）。
6. **黑名单**：不要跑 `./gradlew test` / `testReleaseUnitTest`（schema 不在 release assets，必挂，浪费一轮）。

---

## 2. 测试分层与覆盖现状

### 2.1 分层
- **纯 JVM**：纯函数 / 数据模型逻辑，优先。
- **Robolectric 宿主测试**：耦合 Android 框架的（Room + 文件 + MediaStore + Compose 交互）。
- **Roborazzi 截图基线**：内容确定的叶子组件。

> 判定口诀：**数据层测了 ≠ 界面测了**。新逻辑优先纯 JVM，只有耦合 Android 框架才用 Robolectric（ADR 0029）。
> **Robolectric 跑在 JVM、不走 R8**，抓不到 release 专属回归（ADR 0009：release 开 R8 会改坏 Moshi 反射默认值）→ 不能替代 release 冒烟。

### 2.2 缺口总览（跨模块）
| 维度 | 有 | 缺 |
|---|---|---|
| 数据/文件/DB | ✅ 已覆盖 | — |
| ViewModel/State | ⚠️ `MainViewModel` 冷/热启动构建、首屏状态与主题预设（`StartupPathSmokeTest`） | `MainViewModel` 启动构建以外的状态流转、TagViewModelNew、各 `feature/*/manager/*` 状态机 |
| 界面交互 | ⚠️ 仅少数叶子对话框 | 约 42 个界面单元（各模块文档列自己的） |
| 跨界面流程 | ❌ 零 | 全部 |
| instrumentation | ❌ 仅 1 占位 | 全部 |

> 遗留 TODO（未执行）：`AppDispatchers` 注入机制已建，但业务代码尚未全面改用，仍有大量硬编码 `Dispatchers.*`
> （写 this 时约 361 处）。属测试可注入性改造，未排期。

---

## 3. 三条必知坑（ADR 0029 固化）

1. **JDK 必须 21+**（Robolectric 跑 SDK 36）。
2. `testOptions.unitTests.all { jvmArgs(--add-opens ...) }` 的 16 条缺一不可。
3. **Room schema 挂在 debug 源集 assets** → 迁移测试必须跑 `testDebugUnitTest`，否则读不到 schema。

---

## 4. 「能跑但要注意」

1. `mockk` 声明但零使用（要用直接 import）。
2. `espresso` 声明但零使用（当前无 instrumented UI 测试）。
3. Roborazzi 刻意不装 Gradle 插件 → 无 `recordRoborazziDebug`，录制靠环境变量。
4. **截图基线目录不能叫 `screenshot*`**（`.gitignore` 会吞），现用 `app/src/test/roborazzi-baselines/`，测试包名用 `visual`。
5. `./gradlew test` 会挂 → 永远用 `testDebugUnitTest`。
6. 自定义 task `generateBuildStamp` 在 `preBuild` 跑（`outputs.upToDateWhen{false}`，每次 1–2 秒）。
7. **多 SDK 矩阵测试的锚点要按「行为分界」选，不是取两端**：`@Config(sdk=[...])` 缺的 android-all jar 会按阿里云镜像自动下载（不是只能用已缓存的）。但只取 minSdk+最高 SDK 两端，分界在中间的（Q=29 分区存储、34 部分授权）夹不出真实行为 —— 锚点必须落在每个分界的「恰好跨越侧」。本仓兼容矩阵取 26/29/33/36。低版本（API<30）读不回 `WindowInsetsControllerCompat.getSystemBarsBehavior()`（Impl20 恒返回 0），验沉浸式只能断言 `decorView.systemUiVisibility` 标志位。

---

## 5. 关键文件索引

| 主题 | 文件 |
|---|---|
| 测试运行脚本 | `run-tests.bat` |
| Robolectric 全局配置 | `app/src/test/resources/robolectric.properties`（改 SDK 只改这里） |
| 测试规则集 | `app/src/test/java/.../testutil/` |
| 截图基线 | `app/src/test/roborazzi-baselines/` |
| 测试分层决策 | `docs/adr/0029-testing-layers-robolectric-host-tests.md` |
| release 冒烟红线依据 | `docs/adr/0009-json-codegen-and-parse-normalization.md`（R8 专属回归） |
| 调试手册索引 | `docs/debug_md/INDEX.md` |
