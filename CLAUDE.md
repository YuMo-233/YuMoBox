# CLAUDE.md（YuMoBox 项目级）

## 硬规则（错了会出事）

- **反馈与状态**

  - 全应用**唯一提示条** = `ui/components/AppNoticeBar.kt` 的 `AppNoticeBarHost`，由 `AppMessageBus` 驱动，`MainActivity` 只渲染一次。
  - **任何可点操作必须有反馈**：`AppMessageBus` 提示 **或** 可见状态切换（进行中/完成/失败/禁用）——不允许“点了没反应”。
  - 提示一律走 `AppMessageBus`：`show` / `showProgress` / `showIndeterminate` / `showAction` / `dismiss`。**禁止**裸 `Toast.makeText`、新建 `SnackbarHostState().showSnackbar(...)` 或第二套提示组件。
  - **长任务**（接入/下载/删除/同步）：开始即 `showIndeterminate`/`showProgress`，结束清进行中态并给结果；有按钮的页面同时把按钮切“进行中…”并禁用。

- **提交**：每轮任务完成提交 git；标题 ≤10 字，正文写详细。

- **禁止流水账**：文档/记忆/规则只写结论、规则、指针，不写过程叙事（见 §文档与记忆同步规则）。

## 知识入口（查着用）

- **调试与测试手册**：入口 `docs/debug_md/INDEX.md`（按业务模块拆的界面锚点、测试入口、无人调试 SOP）。做界面调试先读索引，再开 `{模块}_debug.md`；跨模块通用方法在 `common_debug.md`，测试框架全景在 `test_framework_debug.md`。清洗原则见 `INDEX.md` 顶部三条，全仓文档快照见 `LEDGER.md`。

- **测试与验证**

  - 三层（纯 JVM / Robolectric / Roborazzi），出口 `run-tests.bat`；AI/CI 用 `CI=1 ./run-tests.bat`。跑测试**永远用** `testDebugUnitTest`（`./gradlew test` 会因 schema 只在 debug assets 而挂）。需 JDK 21。
  - **单测并行**：`testOptions` 的 `maxParallelForks` 按 CPU 自适应（`min(4, 核数/4)`），环境变量 `YUMO_TEST_FORKS` 覆盖（=1 串行回退）。不改断言/覆盖率。
  - **有效性用变异测试验证，不只看 CI 绿**：日常 `python scripts/mutation_test.py`（默认快跑，只体检 git 改动沾边的目标）；全量用 `--target all`（发版前/改过 harness 时）。CI 绿只证明没编译错/没跑挂，不证明断言抓得住回归。改业务逻辑后应跑一次变异测试；追加目标写进脚本 `TARGETS` 的 `(原文, 替换, 说明)`。`rg` 数行数型 UI 验收覆盖不到，靠 Roborazzi 或渲染断言。
  - **变异并行**：默认 `--workers auto`，用持久 git worktree（`.mutation_worktrees/`，已 git-ignore）隔离；`--workers 1` 回退就地，`--clean` 清池。首次建池慢，之后复用热态。细节与实测见 `docs/test-speedup-report.md`。

- 根 `CONTEXT.md` 是**纯领域术语表**；架构决策进 `docs/adr/`，编号 = 目录现有最大号 +1。

- 临时产物不入库：判据 = **能否从源码或构建重现**（能则不入库：构建日志、生成报告、截图等；不能且是人写的知识才入库）。忽略项见 `.gitignore`。

- 模拟器/真机调试截图一律放 `docs/debug_shots/`（已 `.gitignore`）。

## 用户追加规则（AI 禁止动）

 - 禁止自行修改软件版本号

## 文档与记忆同步规则

### 1. 事实分级存储

| 级别 | 存储位置 | 内容 | 何时写入 |
| --- | --- | --- | --- |
| **代码级** | 源代码本身 | 类名、方法、路由、依赖、注解、配置 | 永不写文档，直接读代码 |
| **流程级** | `docs/` | 测试命令、MCP 步骤、环境搭建、SOP、界面入口路径（最短路径，不写路由字符串）、锚点元素、已知缺陷 | 任务完成后，仅当信息**无法从代码推断**时 |
| **会话级** | 记忆系统 | 用户偏好与协作方式、跨任务通用坑、指向 ADR/文档的薄指针 | 仅当代码 / `docs/adr/` / `git log` 都没有、且影响未来决策时 |

### 2. 写入原则

- **代码能读到的，一律不写文档**（Activity 类名、Compose 路由字符串、依赖版本——直接读代码）。
- **文档只记录“代码之外”的信息**：测试怎么跑、模拟器怎么配、哪个界面需登录、哪个按钮没 id 只能文本定位、卡住判定规则等。
- **记忆只存三类**：①用户偏好与协作方式 ②跨任务通用坑 ③指向 ADR/调试手册的薄指针。不存“任务做了什么”的叙事与“项目现状快照”（查代码 / `docs/adr/` / `git log` 即得）。
- **禁止流水账**：文档与记忆一律写结论/规则/指针，不写过程叙事（逐轮时间线、提交号堆砌、“我做了 X”当规则）。过程细节沉到 `docs/` 对应报告或 ADR。判据：**这条信息不写，未来的 AI 会不会做错事？** 不会 → 别写。

### 3. 任务完成后的同步动作

1. 检查本次信息：代码里已有 → 忽略；代码里没有 → 下一步。
2. 写项目文档（`docs/`，调试手册在 `docs/debug_md/`）：只写流程级，每文件只含单一模块。
3. 维护索引：改/删调试手册后更新 `docs/debug_md/INDEX.md`；全仓级清洗另建/更新 `LEDGER.md` 一次性快照。
4. 写记忆（可选）：仅当发现未解决问题或需下次继续的断点。

### 4. 冲突处理

- 文档与代码冲突 → **以代码为准**，更新文档。
- 记忆与文档冲突 → **以文档为准**，清理记忆。

### 5. 示例

- 新界面 `TagListScreen`（路由 `"tags"`）→ 路由已在代码，不写文档；但“进入需先登录”是流程信息 → 记入 `tag_debug.md`。
- 测试命令 `./gradlew testDebugUnitTest` → task 已在 `build.gradle`，不写文档；但需先启动模拟器 → 把前置条件记入文档。
- 崩溃无法定位 → 记忆记“登录页偶发崩溃，疑内存泄漏”，文档 TODO 区备注。

### 6. 调试手册清洗原则

遵循 `INDEX.md` 顶部三条（只留流程级 / 模块隔离不互引 / 入口用最短路径）。**单一事实源在** `INDEX.md`，此处不重复。
