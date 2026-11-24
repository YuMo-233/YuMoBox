# 0055: 挑刺流水线——团队台本管干活，workflow 只挑刺

**Status: accepted**

## 背景

多代理任务里反复出同一类事故：**挑刺环节没有独立视角**。

- 让 explorer 复审自己的发现、让 fixer 自证"修好了"、让 judge 一人分饰三路终审——三种都踩过（见团队协作记忆）。
- 人为约束（"每轮必须重新派 critic"）在实践中会漏：judge 空闲、critic 闲置，活就滑到同一个人头上。
- 团队体系里所有成员权限相同，**没有任何机制阻止"挑刺的顺手改代码"**。

因此需要把"谁写、谁挑、谁验、谁签字"从**口头规矩**升级为**可执行的结构**。

## 决定

### 1. 两套系统分工，不合并；但挑刺不依赖团队

| | 载体 | 承担 | 理由 |
|---|---|---|---|
| 干活 | 团队（`.claude/team-kits/standard-kit.json` 台本）**或主代理自己** | 探索、施工、验收 | 团队用于需要跨轮记忆与临场协调的活；单干时主代理兼任 |
| 挑刺 | Workflow（`.claude/workflows/critic-round.js`） | 只找茬，不修 | 需要绝对独立、每轮全新视角、物理只读 |

**挑刺 workflow 是独立工具，且与具体项目无关**：只吃 `diff` + `intent`（+ 可选 `projectContext`），不读台本、不感知团队、不假设技术栈。
主代理自己改完代码、跑完测试，直接调它挑刺，是完整合法流程——**不必为了有资格挑刺而先建团队**。只有用户明确要求组队时才照台本建队。

**跨项目通用**：四路视角 prompt 一律不写死任何平台/框架/版本号（无 Android、无 Compose、无 Gradle）。
需要项目专属知识（版本矩阵、项目红线、领域术语）时，由调度员通过 `args.projectContext` 传入，自动拼进找茬/发散者/判卷三处 prompt；
不传则该流水线在任何仓库都能直接跑。这是「同一套挑刺架构喂不同仓库」的唯一扩展点。

**调度员（主代理）是唯一枢纽**。队友不得自行调用 Workflow（完成通知只回调用方会话，会双线分裂）；Workflow 内部的 agent 不感知团队存在，只对传入的快照负责。

### 2. 挑刺 workflow 内部结构

一次调用 = 一轮多视角挑刺：

1. **并行扇出**：默认五路只读 critic（正确性 / 回归 / 兼容 / 性能 / **发散者**），可用 `lenses` 参数裁剪常规四路、`diverge:false` 关掉发散者。
2. **汇总**：一位 judge 去重、剔假阳性、定级（must-fix / should-fix / minor）。
3. **升级门**（可选）：judge 判定高风险（权限/并发/安全/数据迁移）可要求补派 1~2 路新视角 → 二次汇总。

### 发散者（唯一允许超出 diff 的挑刺者）

动因：修"拖拽按钮闪烁重叠"时，同交互族的"拖拽跨容器更新后避让效果消失"没人发现也没修——四路常规 critic 全被 diff 框死，同族路径上的缺陷永远漏网。因此加第五路"发散者"，它是唯一被允许看超 diff 范围的找茬者：

- **强制先枚举入口路径矩阵**：从 diff 推断本次触碰的功能/交互族，枚举全部入口路径（用户可触发 / 程序化触发 / 配置变体），每条标 `covered / uncovered / n-a`，矩阵随结果透传给调度员。禁止跳过矩阵自由联想。
- **只针对 uncovered 路径报 bug**，产出分三类桶，由 judge 归置：
  - `repairIncomplete`（本次改动没修完）→ 并入 confirmed，进主清单；
  - `preExisting`（同场景老毛病，与本次改动无关）→ 单列 `preExisting` 数组返回，**交用户拍板，绝不混入必修清单**；
  - `adjacentRisk`（相邻风险、把握不足）→ 定 minor 或体现在 `needEscalate` 里。
- 判卷规则同步放宽：常规 findings 仍只报"这次改动引起的"，发散者发现（fromLens=发散者）是唯一例外，按 bucket 规则归置，一样要过证据关。
- 发散者与其余四路一样 `agentType: critic-reader`（只读工具白名单 + 快档模型）、独立一次性子代理。

每轮每路都是**全新一次性子代理**，无记忆；跨轮状态由调度员通过 `known` 参数显式传递。修复循环在 workflow 之外，由调度员回派施工队，最多 3 轮，收敛条件是 must-fix 与 should-fix 均为空。

### 3. 硬约束写在代码里，不靠自觉

- **模型分档由 agent 文件承担，脚本不写 model**：找茬的（含发散者、升级补派）一律 `agentType: critic-reader`
  （`.claude/agents/critic-reader.md`，`tools: Read, Grep, Glob`，`model: sonnet`）；
  判卷的一律 `agentType: critic-judge`（`.claude/agents/critic-judge.md`，`tools: Read, Grep, Glob`，`model: opus`）。
  两处 `tools` 白名单 = **物理上无写权限**；`model` 用标准别名自动映射，换模型组只改 `.md`、不动脚本。
  注：本机默认 provider 下 `sonnet` 与 `opus` 别名当前指向同一模型，分档是名义的，换 provider 后自动生效。
- 带 schema 的子代理 prompt 末尾写死「必须调用 StructuredOutput」，防整条 workflow 中断。
- critic 不跑命令，改动内容由调度员取好后作为 `diff` 参数传入。
- 修复判定独占于团队里的 `verifier`；施工队禁止向验收员/挑刺者询问"修好没"。

### 4. 触发方式：显式

重型流程（建队 + 多轮挑刺）**只在用户明确要求时启动**；日常小改由调度员自行处理。避免"改个错别字也开四路挑刺"。

## 落盘位置与同步

| 内容 | 位置 | 入库 |
|---|---|---|
| 挑刺脚本真源 | `REDACTED_DIR\.claude\workflows\critic-round.js` | 是 |
| 找茬角色（只读 + 快档） | `REDACTED_DIR\.claude\agents\critic-reader.md` | 是 |
| 判卷角色（只读 + 强档） | `REDACTED_DIR\.claude\agents\critic-judge.md` | 是 |
| 全局入口 | `REDACTED_USER\.claude\workflows` → 目录联接（junction）指向上行 | — |
| 团队台本 | `REDACTED_DIR\.claude\team-kits\standard-kit.json` + `README.md` | 是 |

**为什么用 junction 而不是硬链接/符号链接**（2026-11-24 实测）：

- 硬链接：`ln` 报 `Invalid cross-device link`——C 盘与 D 盘跨卷，硬链接物理不可能。
- 符号链接：`New-Item -ItemType SymbolicLink` 报「此操作需要管理员权限」。
- 目录联接（`mklink /J`）：免管理员可用，读写穿透验证通过。

真源放项目内（有 git 版本历史），全局目录做 junction 指回来，两边同一份字节。

## 代价与已知限制

- **不是全自动闭环**：workflow 结果回不到队友，必须经调度员每轮手动转。这是"团队管干活 + workflow 管挑刺"组合的固有代价，换取挑刺环节的绝对独立性。
- **judge 不新增 findings**：它发现的疑点只能体现在 `needEscalate` 里，交给下一轮独立 critic 核实——防止 judge 在汇总环节变成第二个挑刺者。
- **发散者只动嘴不越权**：它是唯一能报超 diff 范围问题的挑刺者，但只针对入口路径矩阵中标 `uncovered` 的路径报，且只报不修；`preExisting` 桶的处置权在用户手里。
- **升级门上限 2 路**：防止高风险判定失控刷 agent。
- **workflow 需用户显式授权才能运行**（用户说"跑 workflow"/"ultracode"或直接点名）。写好了不等于会自动跑。
- **未真机运行验证**：本脚本只做了 ESM 语法校验，尚未实际跑过一轮。首次运行时要重点看两处：
  ① 自定义只读 agent（`critic-reader` / `critic-judge`）能否正常调用 `StructuredOutput`（若不能，会在找茬阶段报"ended without calling StructuredOutput"）；
  ①b 自定义 agent 名能否被 workflow 的 `agentType` 正确解析（`.claude/agents/*.md` 的 `name` 字段须与引用一致）；
  ② 重名解析——脚本同时可见于项目 `.claude/workflows/` 与全局 junction `~/.claude/workflows`（同一目录），若按名字调用报重名，删全局 junction 即可。

## 相关

- `.claude/workflows/critic-round.js`——挑刺脚本本体（层次、schema、升级门实现）。
- `.claude/team-kits/standard-kit.json`——团队台本（成员、任务依赖、循环上限）。
- `.claude/team-kits/README.md`——给人看的中文使用说明。