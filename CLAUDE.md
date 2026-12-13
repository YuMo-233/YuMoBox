# CLAUDE.md（YuMoBox 项目级）

## 硬规则（错了会出事）

- **反馈与状态**
  - 提示条全应用只有一个：`ui/components/AppNoticeBar.kt` 的 `AppNoticeBarHost`，`AppMessageBus` 驱动，`MainActivity` 只渲染一次。
  - 用户可点的操作按钮必须有反馈：`AppMessageBus` 即时提示或状态切换（进行中/完成/失败/禁用），至少其一。
  - 提示一律走 `AppMessageBus`：`show`（文字）/`showProgress`（确定进度）/`showIndeterminate`（不确定长任务）/`showAction`（带动作，如撤回）/`dismiss`。
  - 禁止：新建 `SnackbarHostState().showSnackbar(...)`、裸 `Toast.makeText`（新代码）、另造第二套提示条/吐司组件。
  - 长任务（接入/下载/删除/同步）：开始即 `showIndeterminate`/`showProgress`，结束清进行中态并给结果提示；有按钮的页面切成"进行中…"并禁用。
- **提交**：每轮任务完成提交 git；标题 ≤10 字，正文写详细。
- **禁止流水账**：只写结论、规则、指针，不写"某轮干了啥"的过程叙事（见 §文档与记忆同步规则）。
- **云端测试**（Item 263 及其 PR 引入 `.github/workflows/`；本文件不新建 workflow）
  - 能上 GitHub Actions 的测试全部上云端：编译、构建、单测、变异测试一律不在本机跑；本机不起 JVM，不敲 `./gradlew`、不跑 `run-tests.bat`。
  - 本机只留两类：须有窗口的真机终验（观感、手感、鼠标拖动）、主人明说本地跑的。
  - push / PR 跑 `assembleDebug` + `testDebugUnitTest` + `lintDebug`；变异测试单独一个 workflow，不随每次 push 跑。
  - `run-tests.bat`、`scripts/mutation_test.py` 保留，标注"本地可跑，优先走 CI"。
  - 云端前提：JDK 21；先 `chmod +x gradlew`（仓库内 `gradlew` 权限位 `100644`）；runner 自带 Android SDK 够用；CI 里 `settings.gradle.kts` 各 repositories 块最前面插 `gradlePluginPortal()`/`google()`/`mavenCentral()`（阿里云镜像在 runner 上 502，保留只服务本机、不改不提交）。

## 知识入口（查着用）

- 调试与测试手册：入口 `docs/debug_md/INDEX.md`（界面锚点、测试入口、无人调试 SOP）。界面调试（AI 或人工）先读索引，再开对应 `{模块}_debug.md`；通用方法 `common_debug.md`，测试框架 `test_framework_debug.md`，全仓快照 `LEDGER.md`。
- 测试与验证
  - 三层（纯 JVM / Robolectric / Roborazzi），出口 `run-tests.bat`；AI/CI 用 `CI=1 ./run-tests.bat`。
  - 跑测试永远用 `testDebugUnitTest`（`./gradlew test` 会因 schema 只在 debug assets 而挂）。
  - 单测并行：`testOptions.maxParallelForks` 默认按 CPU 自适应（`min(4, 核数/4)`），`YUMO_TEST_FORKS` 覆盖（=1 纯串行回退）；不改断言/覆盖率。
  - 变异测试验证断言有效性，不只看 CI 绿（CI 绿只证明没编译错、没跑挂）：日常跑 `python scripts/mutation_test.py`，默认即快跑、只体检 git 改动沾边的目标（见 `scripts/README.md`）；全量覆盖加 `--target all`（发版前/改 harness 时），改过业务逻辑的单测后跑一次；追加目标在 `TARGETS` 写 `(原文, 替换, 说明)`。`rg` 数行数型 UI 验收覆盖不了，靠 Roborazzi/渲染断言。
  - 变异并行：默认 `--workers auto`，持久 git worktree（`.mutation_worktrees/`，已 git-ignore）隔离；`--workers 1` 回退旧就地行为、`--clean` 清池；首次建池慢、之后复用热态，实测见 `docs/test-speedup-report.md`。
- 根 `CONTEXT.md` 是纯领域术语表（只收领域语言）；架构决策进 `docs/adr/`，编号取目录现有最大号 +1。
- 临时产物不入库，判据 = 能否从源码或构建重现：能重现则不入库（日志、报告、截图等），不能且是人写的知识才入库。忽略项见 `.gitignore`。
- 模拟器/真机调试的截图一律放 `docs/debug_shots/`（已 `.gitignore`）。

# 用户追加规则（AI禁止动以下规则）
 - 禁止自行修改软件版本号

## 文档与记忆同步规则

### 1. 事实分级存储

| 级别 | 存储位置 | 内容 | 何时写入 |
|---|---|---|---|
| **代码级** | 源代码本身 | 类名、方法、路由、依赖、注解、配置 | 永不写文档，直接从代码读取 |
| **流程级** | 项目文档（`docs/`） | 测试命令、MCP操作步骤、环境搭建、SOP、界面入口路径（用最短路径，不写路由字符串）、锚点元素、已知缺陷 | 任务完成后，仅当信息**无法从代码直接推断**时写入 |
| **会话级** | 记忆系统 | 用户偏好与协作方式、跨任务通用坑、指向 ADR/文档的薄指针 | 仅当「代码 / `docs/adr/` / `git log` 都没有、且会影响未来决策」时写入 |

### 2. 写入原则

- **代码能读到的，一律不写文档**。例如：Activity类名、Compose路由字符串、build.gradle中的依赖版本——这些直接在代码里找。
- **文档只记录“代码之外”的信息**：测试怎么跑、模拟器怎么配、哪个界面需要登录、哪个按钮没有id只能用文本定位、卡住判定规则等。
- **记忆只存三类**：①用户偏好与协作方式 ②跨任务可复用的通用坑 ③指向 ADR/调试手册的薄指针。
  **不存**「这个任务做了什么」的叙事与「项目现状快照」——那些查代码 / `docs/adr/` / `git log` 即得，写进记忆只是会过时的第三份副本。
  例：「云同步已升级为双向」→ 不写，`docs/adr/0030` 里有；「vivo 会吞 Log.d 日志」→ 写，代码与 ADR 都查不到。
- **禁止流水账**：文档与记忆一律写**结论/规则/指针**，不写“某轮干了啥”的过程叙事。
  禁：逐轮时间线（“第二轮…四修…”“实见（一次干净收口）…”）、提交号堆砌、把“我做了 X”当规则写。
  留：**为什么这么定**（取舍/红线，代码读不到）、**怎么验证**、**指向 ADR/调试手册/报告**的指针。
  过程细节该沉到 `docs/` 里对应的报告或 ADR（如实测数字沉 `docs/test-speedup-report.md`），正文只留指针。
  判据一句话：这条信息**不写，未来的 AI 会不会做错事**？不会 → 别写。

### 3. 任务完成后的同步动作

每次任务结束时，依次执行：

1. **检查本次产生的信息**：哪些是代码里已有的？→ 忽略。哪些是代码里没有的？→ 进入下一步。
2. **写入项目文档**（`docs/`，调试手册在 `docs/debug_md/`）：只写流程级信息，每个文件只含单一模块内容。
3. **维护索引**：改/删调试手册后更新 `docs/debug_md/INDEX.md`；全仓级清洗另建/更新 `LEDGER.md` 一次性快照。
4. **写入记忆**（可选）：仅当本次发现了未解决的问题、或需要下次继续的断点。

### 4. 冲突处理

- 文档与代码冲突 → **以代码为准**，更新文档。
- 记忆与文档冲突 → **以文档为准**，清理记忆。

### 5. 示例

- 发现新界面 `TagListScreen`（Compose路由 `"tags"`）→ 代码里已有路由定义，**不写文档**。但如果进入该界面需要先登录，则把“需要登录”这个流程信息记入 `tag_debug.md`。
- 确认测试命令 `./gradlew testDebugUnitTest` → 代码里的 `build.gradle` 已有 task，**不写文档**。但如果该命令需要先启动模拟器，则把“前置条件”记入文档。
- 遇到崩溃但无法定位 → 记忆里记“登录页偶发崩溃，疑为内存泄漏”，文档 TODO 区备注。

### 6. 调试手册清洗原则

维护 `docs/debug_md/` 时遵循 `INDEX.md` 顶部三条（只留流程级 / 模块隔离不互引 / 入口用最短路径）。**单一事实源在 INDEX.md**，此处不重复。
