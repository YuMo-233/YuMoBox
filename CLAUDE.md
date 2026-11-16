# CLAUDE.md（YuMoBox 项目级）

## 调试 / 测试文档入口

- **无人调试手册索引：`docs/debug_md/INDEX.md`** —— 按业务模块拆分的界面锚点、测试入口与无人调试 SOP。
  要做任何界面调试（AI 或人工），**先读这份索引**，再打开对应 `{模块}_debug.md`。
  跨模块的通用方法在 `common_debug.md`，测试框架全景在 `test_framework_debug.md`。
  清洗原则见 `INDEX.md` 顶部三条；全仓文档判定快照见 `docs/debug_md/LEDGER.md`。
  （原 `docs/debug_map.md` 与 `docs/testing_handbook.md` 已并入上述文件并删除。）

## 项目约定

- 根 `CONTEXT.md` 是**纯领域术语表**（只收领域语言）；架构决策进 `docs/adr/`，编号取目录现有最大号 +1。
- 测试：三层（纯 JVM / Robolectric / Roborazzi），出口 `run-tests.bat`；AI/CI 用 `CI=1 ./run-tests.bat`。
  跑测试**永远用 `testDebugUnitTest`**（`./gradlew test` 会因 schema 只在 debug assets 而挂）。需 JDK 21。
  **单测并行**：`testOptions` 里 `maxParallelForks` 默认按 CPU 自适应（`min(4, 核数/4)`，16-20 核=4），
  可用环境变量 `YUMO_TEST_FORKS` 覆盖（=1 纯串行）。这是唯一的单测提速开关，不改断言/覆盖率。
- **测试有效性用变异测试验证，不只看 CI 绿**：日常跑 `python scripts/mutation_test.py --changed`
  （只体检 git 改动沾边的目标，见 `scripts/README.md`）；发版前/改过 harness 时跑
  `--target all`。CI 通过只证明没编译错、没跑挂，不证明断言抓得住回归。
  给改动的业务逻辑加/改单测后，应跑一次变异测试；追加目标在脚本 `TARGETS` 里写 `(原文, 替换, 说明)`。
  注意：`rg` 数行数型 UI 验收无法用变异测试覆盖，那类靠 Roborazzi 或渲染断言。
  **变异并行**：默认 `--workers auto`（`min(3, 核数/6)`，16-20 核=3），用持久 git worktree
  （`.mutation_worktrees/`，已 git-ignore）隔离，每 worker 独立 daemon。**首次运行建池较慢（~2 分钟），
  之后复用热态（~1.5-2 分钟）**；`--workers 1` 回退旧就地行为、`--clean` 清池。
  瓶颈是每批固定税（KSP+编译+Robolectric 启动 ~15s，12 批串行 ~4 分钟），并行是唯一降本手段，
  16GB 机器上 3 路是甜点、4 路因争抢反而更慢。
- 提交：每轮任务完成提交 git；标题 ≤10 字，正文写详细。
- **手册维护**：改调试手册遵循 `docs/debug_md/INDEX.md` 顶部清洗三原则；新增/删除模块文档须同步更新 INDEX 索引。
- 临时产物不入库，判据 = **能否从源码或构建重现**（能重现则不入库：构建日志、生成报告、截图等；不能且是人写的知识才入库）。具体忽略项见 `.gitignore`。
- **模拟器/真机调试产生的所有截图一律放 `docs/debug_shots/`**（该目录已 `.gitignore`，不入库）。不要在仓库根或临时目录散落截图。

## 反馈与状态（硬规则）

- **全应用只有一个提示条**：`ui/components/AppNoticeBar.kt` 的 `AppNoticeBarHost`，由 `AppMessageBus` 驱动，`MainActivity` 只渲染一次。
- **任何用户可点的操作按钮，必须产生反馈**：即时提示（`AppMessageBus`）**或**可见状态切换（进行中/完成/失败/禁用），二者至少其一。不允许"点了没反应"。
- **提示一律走 `AppMessageBus`**：`show`（文字）/ `showProgress`（确定进度）/ `showIndeterminate`（不确定长任务）/ `showAction`（带动作，如撤回）/ `dismiss`。
- **禁止**：新建 `SnackbarHostState().showSnackbar(...)`、裸 `Toast.makeText`（新代码）、另造第二套提示条/吐司组件。
- **长任务**（接入/下载/删除/同步）必须：开始时立即 `showIndeterminate`/`showProgress`，结束时清掉进行中态并给结果提示；有按钮的页面同时把按钮切成"进行中…"并禁用。


# 用户追加规则（AI禁止动以下规则）
 - 禁止自行修改软件版本号

## 文档与记忆同步规则

### 1. 事实分级存储

| 级别 | 存储位置 | 内容 | 何时写入 |
|---|---|---|---|
| **代码级** | 源代码本身 | 类名、方法、路由、依赖、注解、配置 | 永不写文档，直接从代码读取 |
| **流程级** | 项目文档（`docs/`） | 测试命令、MCP操作步骤、环境搭建、SOP、界面入口路径（用最短路径，不写路由字符串）、锚点元素、已知缺陷 | 任务完成后，仅当信息**无法从代码直接推断**时写入 |
| **会话级** | 记忆系统 | 当前进度、未解决问题、临时发现、TODO原因 | 仅当文档未覆盖且未来需要继续时写入 |

### 2. 写入原则

- **代码能读到的，一律不写文档**。例如：Activity类名、Compose路由字符串、build.gradle中的依赖版本——这些直接在代码里找。
- **文档只记录“代码之外”的信息**：测试怎么跑、模拟器怎么配、哪个界面需要登录、哪个按钮没有id只能用文本定位、卡住判定规则等。
- **记忆只记录“会话内临时状态”**：本次探索到哪里中断了、某个崩溃的初步猜测、尚未验证的假设。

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