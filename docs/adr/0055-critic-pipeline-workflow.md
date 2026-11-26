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
| 挑刺 | 插件 Workflow（`critic-pipeline:critic-round`） | 只找茬，不修 | 需要绝对独立、每轮全新视角、物理只读 |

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

### 2b. 设计档（design-round）：只查结构代理，玩家原话不许当证据

审游戏设计本身。趣味性主观、AI 不能真玩一局，因此本档**不评判"好不好玩"**，只查能落到配置或代码的结构代理指标；沿用画面档的扣分表（5 分制）与双闸门收敛。

- **维度库 11 维**（1.6.0 起，原 7 维）：数值平衡 / 经济与成长曲线 / 地图与关卡结构 / 收集与分支结构 / Boss 与敌人机制多样性 / 趣味性结构代理 / 合作性 / 合作趣味 / 双人差分与对等 / 突发意外趣味 / 玩家反馈的心理机制。后四维 `minPlayers: 2`，单人局自动关；`dimensions` 白名单可手动越闸。
- **分诊层（1.6.0）**：`goal` 往往是大方向，固定维度装不下会静默吞掉。每轮先派只读分诊员判任务类型（`TYPE_PROFILES` 五类：balance-tuning / level-content / boss-encounter / coop-experience / full-mixed）与维度集，并把 goal 逐条归位。显式传 `type` 或 `dimensions` 时跳过分诊（显式优先）；分诊结果无效则兜底 full-mixed 且标 `triageFallback`。
- **目标未覆盖**：归不进去的进 `uncoveredGoals`（存进 `progressRecord` 持续跟账），拦住收敛（停因 `goal-uncovered`，排在 converged 之后）；调用方补证据 / 加维，或传 `acceptUncovered: true` 才放行。
- **逐轮模式（1.6.0）**：`history` 空 → `explore`（全量挖），否则 → `verify`。verify 由只读核对员把旧账逐条判 fixed / still-present / worsened / untestable，并把 `changes` 映射到受影响维度；只对涉改维与旧账所在维重打分 + 定向回归镜头，其余沿用上轮分数（`carried`）。旧账没清完不算收敛。
- **不适用维度**：项目根本不存在该设计面时标 `not-applicable`，不计分、不进 unassessed / belowTarget、不阻塞收敛，单列返回并写清理由。
- **玩家反馈必须两级落锚**：先映射心理学机制（自我决定论三需求 / 心流 / 损失厌恶 / 变比率强化 / 沉没成本 / 峰终），再落到数值:行 / 模拟输出 / 代码位置 / 参考口径。落不了锚的进 `unverifiedFeedback`，**不计分、不阻塞收敛**。
- **anchorKind 枚举物理禁止 feedback**（只有 numeric-config / sim-output / code / benchmark）：玩家原话在结构上不可能被当成证据，这是本档可信度的地基，不靠模型自觉。
- **证据造假硬阻断**：细节评委抽查锚点与真实配置是否对得上；用情绪冒充结构证据、锚点指向不存在的行、编造玩家没说过的话 → `evidenceIntegrity.blocked=true`，本轮不算达标。
- **取证四类入口**（`simPlan.run` / `simPlan.checks` / `simPlan.codePaths` / `feedback` / `benchmarkRefs`）至少给一个，否则早退。
- **五个只读角色**：`critic-design-triager`（分诊：类型 + 维度 + 目标归位 + 不适用维度；最多读 12 文件 × 每文件 200 行，禁 Bash/联网）、`critic-design-analyst`（调研/取证/逐维找茬/心理机制解析，保留执行模拟命令的能力）、`critic-design-verifier`（复检核对；禁写工具但**保留 Bash** 以便重跑上轮模拟复测）、`critic-design-detail-judge`（假达标/证据造假/阈值漂移）、`critic-design-judge`（分片判卷 + 汇流判卷）。同样用 `disallowedTools` 而不用 `tools` 白名单。
- **快/全两档与默认深度（1.6.0）**：设计档 `full` 逐维一路、`quick` 并六路（数值与经济 / 地图与内容结构 / 趣味结构 / 反馈心理 / 多人协作 / 突发意外）。**默认深度随模式走**：explore 默认 full、verify 默认 quick（涉改维少，合并跑够用）；显式传 `depth` 覆盖。合并只改并行粒度，不改判据。
- **体量闸门（1.6.0）**：每维 findings ≤ 8、每片 items ≤ 24、汇流 digest ≤ 80 条、取证序列化 ≤ 60K 字符，超出按严重度截断并标丢弃数。判卷输出撞过上游上限（见 §3b），输入侧同样可能撑爆，闸门是硬约束。
- **停因优先级（1.6.0 定稿）**：`converged` → `goal-uncovered` → `evidence-blocked` → `max-rounds` → `stalled` → `insufficient-evidence`；`continue` 表示证据还不够判但无造假。

### 3. 硬约束写在代码里，不靠自觉

- **模型分档由 agent 文件承担，脚本不写 model**：找茬的（含发散者、升级补派）一律 `agentType: 'critic-pipeline:critic-reader'`
  （插件 `agents/critic-reader.md`，`model: sonnet`）；判卷的一律 `agentType` 指向 `critic-pipeline:critic-judge`（代码/画面档）或 `critic-pipeline:critic-design-judge`（设计档），`model: opus`。
  只读隔离用 **`disallowedTools` 禁用表**（Write/Edit/NotebookEdit/Bash/Agent/Workflow/WebFetch… 全禁），**不能**用 `tools` 白名单——
  实测本机 Claude Code 构建里，agent 一旦写了 `tools` 白名单，workflow 注入的 `StructuredOutput` 就被挡掉，所有带 schema 的子代理必然交不出结果、整轮卡死。
  不写 `tools` 时 agent 继承父级全部工具（引擎行为：`tools` omitted → inherits all tools from parent），`StructuredOutput` 才在列。`model` 用标准别名自动映射，换模型组只改 `.md`、不动脚本。
  注：本机默认 provider 下 `sonnet` 与 `opus` 别名当前指向同一模型，分档是名义的，换 provider 后自动生效。
- 带 schema 的子代理 prompt 末尾写死「必须调用 StructuredOutput」，防整条 workflow 中断。
- critic 不跑命令，改动内容由调度员取好后作为 `diff` 参数传入。
- 修复判定独占于团队里的 `verifier`；施工队禁止向验收员/挑刺者询问"修好没"。

### 3b. 判卷必须分片：单次输出上限是硬墙

判卷曾把全部镜头结果一次性拼进 prompt、一次性吐出全部终裁。镜头一多就撞上游单次输出上限（`error: max_output_tokens`：
`The model's tool call was truncated at an upstream length limit...`），子代理全程 thinking 却一次 tool_use 都没发起，
整轮报废。实测触发案例：8 路镜头时判卷 prompt 段 10.4 万字符、thinking 累计 16.7 万字符；同为 4 路时判卷输出 2.7 万字符可正常完成
——**是规模相关，不是必现**，所以不能靠"这次跑通了"当验证。

三档统一改为两层：

1. **分片判卷**：每一路找茬配一个判卷，只审该路自己报的 findings。**引用式输出**——只回编号 + `keep|drop` + 定级
   （设计档可改判 `anchorKind`、代码档发散者片可改判 `bucket`），缺陷正文/位置/证据由脚本从原始 findings 回填。
   prompt 里仍带裁剪后的取证材料供核对证据，但明写「不要从中另找新缺陷」，防分片自行扩张。
2. **汇流判卷**：只读各片小结论（维度分数摘要 + 保留项紧凑清单，位置/问题各自截到 120/160 字），做跨片去重
   （`mergeClusters` 用编号给合并组，脚本只留每组第一条）、统一严重度（`severityOverrides`）、校对路径矩阵与升级判断。
   保留项为空时跳过，不白跑一路。

配套口径：

- **分片失败降级**：某片没交回结果时，该片 findings 原样保留并计数，不拖垮整轮。
- **扣分项一律沿用镜头原文**：分片只能改分数与理由，保证「5 − 扣分合计」可核验；汇流不再改扣分项。
- **硬阻断移回脚本层**：抄袭/证据造假由细节评委结论直接触发，不再依赖判卷转述，防洗白。
- **代码档升级补派**同样走分片判卷并入，不回到全量判卷。

### 3c. 参考做法只贴事实层：给菜谱与口径，不给处方

基准调研产出的 `benchmarkBrief` 逐维写着参考作品做对了什么、可核验口径、出处，但此前 `handoff` 只拼差距，
施工队看不到"人家好在哪"。画面档与设计档现在对**未达标维**在扣分行后附三行：
参考做法（裁 160 字）、可核验口径最多 2 条、出处 1 条。

四条硬口径：

- **处方不出自挑刺者**：只贴事实与口径，不写"你应该怎么改"。判卷一旦开始出主意，下一轮就会审自己出过的主意，
  独立性不保；而且"这样更好玩/更好看"本身不可核验。
- **零新增模型输出**：清单由脚本从 `benchmarkBrief` 机械拼接，不新增一路 agent、不加大模型输出，避免重新撞 3b 的输出上限。
- **占位符永不外贴**：调研失败时 `fallbackBrief` 写的是「（基准未覆盖，按通用质量线判断）」，
  脚本识别后整段跳过，末尾显式写「本轮无有效基准 brief，未附参考做法」，不许把假优点当研究结论贴出去。
- 画面档另加一行铭文：参考做法仅供技法层借鉴，禁止照搬具体构图、素材、界面布局。

### 3d. 基准 brief 必须落盘：调研成果跨轮、跨会话复用

基准调研是两档里最贵的一步（画面档要查参考作品的公开技术拆解，设计档要查攻略与开发者分享），
但此前只活在单次调用的返回值里——多轮迭代换个会话就从头再研，前面的成果全丢，且每次口径可能略有差异，
导致分数在"基准换了"和"真的改进了"之间分不清。

落盘约定（两档同构）：

- **读写人是调度员，脚本不碰磁盘**。workflow 脚本在沙箱里没有文件权限；找茬角色又全部只读，
  让 agent 写盘会破坏独立性红线。脚本只做「校验 + 打标」，读写写进各档 SKILL.md 的固定步骤。
- **一档一份**：`.critic/benchmark-quality.json` 与 `.critic/benchmark-design.json`。两档维度完全不同，不混存。
- **四个元数据**：`revision`（修订号）/ `fetchedAt`（调研日期）/ `appliesTo`（适用项目版本）/ `origin`（research / fallback）。
  后三个由调研 agent 或脚本补，`revision` 由脚本机械递增。
- **过期只认变更**：参考作品集合变了，或 `args.projectRef` 与 `appliesTo` 不一致才重研；
  时间不触发（参考作品不会随时间变化，硬设天数只会白跑调研）。
- **写回只发生在重研后**：复用轮不动文件、不递增 `revision`。否则修订号逐轮上涨，
  「口径是否真的变过」这个凭据就失效了。
- **跨版本不比分数**：`revision` 变了即停因 `brief-revised`，排在 `converged` 之后、硬阻断之前。
  口径换了要明说换了，不让"基准更换"伪装成"停滞"。旧进度记录缺该字段视为版本不明，不参与判定。
- **占位兜底不落盘**：调研失败的 `origin=fallback` 一律重研，写回状态记 `unused`；
  JSON 损坏时由调度员报错并提示人工备份，不静默当无文件重来。
- 基准文件是本机调研产物，`.critic/` 由调度员在首次落盘前加进项目 `.gitignore`。

### 3e. 取证移出 workflow：证据包 + 受限取数口子（设计档）

单轮 design-round 实测 42 个子代理、input 12,650,780 + cache 68,013,974 tokens、thinking 4,472,110 字符。浪费的大头不是模型多想，而是**同一份取证材料被序列化进每个镜头与判卷的 prompt**（`boundedEvidence` 硬切 60K 字符），再乘以镜头数与轮次；其次是子代理自由满项目翻代码（单镜头 150 次 `grep/sed/awk`）、脚本 96KB 内联永久占主会话历史。

决定：

- **取证在 workflow 之前**：调度员先调插件自带 MCP server `critic-evidence` 的 `prepare_evidence`，跑 `run`/`checks` 命令、读 `codePaths`，把结果拍平成带标签的条目，落盘 `<项目>/.critic/evidence/<label>/`（`index.json` + `entries.jsonl` + `raw/`），只返回索引表与 `evidenceDir`。workflow 只收 `args.evidenceDir`；缺了就明确早退 `missing args.evidenceDir`，不静默降级。
- **prompt 只带目录与关键词**：删掉内置取证员 agent 与 `EVIDENCE_SCHEMA`/`EVIDENCE_PROMPT`/`boundedEvidence`，各角色 prompt 统一换成 evidenceBlock（evidenceDir + 建议关键词 + 取法）。角色按需 `get_evidence_slice({evidenceDir, query})` 取切片，缺什么写 `coverageGaps` 交调度员补。
- **机械核对先行**：`verify_anchors` 批量核 `path` + `line±window` + `expectText|expectNumber`，全过只抽样，失败项才逐条深看——把细节评委从上百轮逐条读文件压到个位数调用。
- **工具面板收口**：设计档角色不用 `tools` 白名单（本机构建下声明 `tools` 会过滤掉引擎注入的 `StructuredOutput`，见 §3），改用 `disallowedTools` 禁掉 Read/Grep/Glob/Bash/PowerShell/WebFetch/WebSearch、全部子代理与团队/会话工具、free-search 全部工具、`computer-use`、`serena`——`serena_repl` 是能读写还能跑 shell 的万能口子，禁内部工具做不到，只能整条禁。`prepare_evidence` 只给调度员（它等于任意命令执行）；`run_task` 只留给复检核对员重跑上轮命令。
- **基准调研独立成角色**：`critic-design-researcher`，只拿 free-search 工具，不碰项目源码。
- **脚本传法改 `scriptPath`**：不再把 90KB 脚本内联进 Workflow，改 `Workflow({scriptPath})`；结果随 task-notification 返回（含完整 `result`），不必读 journal、不必轮询 TaskOutput。

验证：`node scripts/selftest-mcp.mjs` 25 条断言全过；`node scripts/dryrun-design-round.cjs <case>` 30 用例全绿；`claude plugin validate` 通过。真实端到端由用户重启后自跑，对比基线 = 42 子代理 / input 12.65M / output 1.54M。

### 3f. 调研员的取数分两级：免费搜索优先，被反爬拦住才开真浏览器

反爬不是「国外站点被墙」这一类问题——`calamitymod.wiki.gg`、`terraria.wiki.gg`、GitHub 在本机 curl 直连都是 200，但 free-search 的 fetch 走的是无头抓取，会被 Cloudflare 判成机器人，返回 `Just a moment... Verification successful` 这种 103 token 的验证页壳。

决定：

- **优先级固定**：先 free-search（毫秒到秒级），只有返回验证页 / 403 / 空壳 / 明显不完整时才降到 `browse_fetch`。写进 `critic-design-researcher` 硬约束，不靠角色自觉。
- **新增 `critic-browse` MCP**（`mcp/browse-server.mjs`）：零依赖 stdio，只暴露一个 `browse_fetch({url, maxChars, start, timeoutMs, challengeWaitMs, contentSelector, includeLinks})`。每次调用 spawn 一个 `ego-browser nodejs` 子进程，用真实 Chromium（带用户配置）打开页面，自动识别验证页并等它放行，返回标题 + 正文纯文本 + 页面内链接（不含登录类链接）。
- **工具面只开一个**：不加 click、不加 search。调研员要下一页就从返回的链接清单里挑，避免把 MCP 做成半个浏览器自动化。
- **谁能用**：只给 `critic-design-researcher`；其余 9 个 agent 的 `disallowedTools` 全禁。镜头仍只能用证据包 + `code_query`。
- **代价如实记**：每页约 2 秒 + 一个浏览器进程，只当兜底；依赖本机装有 ego-browser，路径可用环境变量 `EGO_BROWSER_BIN` 覆盖，脚本按「真 exe → PATH 命令名」顺序发现，找不到时明确报错。

验证：`node scripts/selftest-browse.mjs` 11 条断言全过（真实抓 `calamitymod.wiki.gg` 拿到 2535 字符正文，1.2 秒）。实测对比：同一 URL 下 free-search 返回 103 token 验证页壳，`browse_fetch` 返回 4800 字符真实正文（含 `Class setups / Lore / Mod progression / Items` 等导航）。批量 2 页 2.2 秒。

### 3g. 加参考作品走增量补维，不整份重研

往参考名单里**追加**新作品时，旧口径不该被白扔一遍：旧维还没达标、旧分还得当基线。

决定（用户拍板两条）：

- **增量轮不停轮**：只标 `briefAffectedDims`（被新参考改写的维），其余维仍可比，本轮照常判收敛。停因 `brief-revised` 收窄为「整套尺子换了」——参考被移除、`projectRef` 变了、旧文件是占位兜底，才拦成校准轮。
- **patch 可改旧维，但必须写 `changeReason`**：空理由的改动当漂移处理（宁可不动），重写维清单与理由进 `benchmarkBrief.changes`（最近 20 条），可查可回退。
- **失败可回退**：增量调研没产出时沿用旧 brief（`briefMode='unchanged'`、`briefPatchFailed=true`），修订号不 bump，下轮再试；不静默把半成品口径落盘。
- **底稿不重抄**：patch prompt 给出旧口径全文作为底稿，只列要改的维；没列的维等于保留。

验证：设计档干跑 32 用例全绿（新增 `patch-refs` / `patch-fail`）；画面档 14、代码档 5 不受影响。

### 3h. 证据正文删掉后，裁决角色反而更贵——改为按索引 id 定点取

3e 把证据正文从所有 prompt 删走后，实测出现反向结果：找茬镜头省了（单只 4.08M→2.13M），但**判卷 2.43M→5.50M、复检 1.97M→4.32M**。原因是镜头本来就要探索，而判卷 / 复检 / 细节评委只做裁决、不需探索，删掉证据后它们被迫自己按关键词反复搜（单只调用次数从 125 涨到 405）。

决定：

- **`prepare_evidence` 的索引表必须传进 workflow**：新增 `args.evidenceIndex`（`{id, kind, source, tags, summary, lineCount}`，只含元数据）。索引表原本就被丢弃，这是浪费的根源。
- **按角色维度在索引里筛条目，直接给 id**：prompt 写明「只调一次 `get_evidence_slice({ids})`」，且限制补看代码次数（镜头 4 次、复检 2 次、细节评委与分片判卷 0 次）。索引里无匹配条目时退化为一次关键词查询，不给「自己慢慢试」的口子。
- **未传索引时回退旧口径**：不破坏既有调用方；但日志会明说「裁决角色会变贵，建议传入」。
- **锚点核对一律机械先行**：`verify_anchors` 批量核（文件存在 + 行号±窗口内有该文本/数值），失败项才深看——把原来 231 轮的逐条读原文压到个位数调用。

验证：设计档干跑 33 用例全绿（新增 `evidenceindex`：断言镜头按 id 取、无关条目不被推送、无匹配维走单次查询、细节评委与分片判卷不吃关键词块）；画面 14 / 代码 5 退出码 0。真实跑由用户重启后自跑。

### 4. 触发方式：显式

重型流程（建队 + 多轮挑刺）**只在用户明确要求时启动**；日常小改由调度员自行处理。避免"改个错别字也开四路挑刺"。

## 落盘位置与同步

| 内容 | 位置 | 入库 |
|---|---|---|
| 代码档脚本真源 | `<插件仓库>\workflows\critic-round.js` | 是 |
| 画面档脚本真源 | `<插件仓库>\workflows\quality-round.js` | 是 |
| 设计档脚本真源 | `<插件仓库>\workflows\design-round.js` | 是 |
| 找茬角色（只读 + 快档） | `<插件仓库>\agents\critic-reader.md` | 是 |
| 判卷角色（只读 + 强档；分片判卷与汇流判卷共用） | `<插件仓库>\agents\critic-judge.md` | 是 |
| 视觉挑刺角色（调研/取证/找茬） | `<插件仓库>\agents\critic-vision-reader.md` | 是 |
| 细节评委角色（假达标/抄袭） | `<插件仓库>\agents\critic-detail-judge.md` | 是 |
| 基准 brief 落盘（项目本地） | `<项目>\.critic\benchmark-quality.json` / `benchmark-design.json` | 否 |
| 设计分诊员（类型/维度/目标归位/不适用维） | `<插件仓库>\agents\critic-design-triager.md` | 是 |
| 设计核对员（复检旧账四态 + 改动映射） | `<插件仓库>\agents\critic-design-verifier.md` | 是 |
| 设计基准调研员（只查公开资料） | `<插件仓库>\agents\critic-design-researcher.md` | 是 |
| 设计分析师（逐维找茬/心理机制） | `<插件仓库>\agents\critic-design-analyst.md` | 是 |
| 证据 MCP server（prepare_evidence / get_evidence_slice / code_query / verify_anchors / run_task） | `<插件仓库>\mcp\evidence-server.mjs` + `.mcp.json` | 是 |
| 真浏览器 MCP server（browse_fetch；只给基准调研员） | `<插件仓库>\mcp\browse-server.mjs` + `.mcp.json` | 是 |
| 证据包（项目本地） | `<项目>\.critic\evidence\<label>\`（index.json + entries.jsonl + raw/） | 否 |
| 设计细节评委（假达标/证据造假/阈值漂移） | `<插件仓库>\agents\critic-design-detail-judge.md` | 是 |
| 设计判卷角色（分片判卷 / 汇流判卷） | `<插件仓库>\agents\critic-design-judge.md` | 是 |
| 零成本干跑 | `<插件仓库>\scripts\dryrun-quality-round.cjs`、`scripts\dryrun-design-round.cjs`、`scripts\dryrun-critic-round.cjs` | 是 |
| MCP 自测 | `<插件仓库>\scripts\selftest-mcp.mjs`（25 条断言，起 stdio server 全链路） | 是 |
| 插件 manifest | `<插件仓库>\plugin.json` + `.claude-plugin/plugin.json` | 是 |
| 公开 GitHub 仓库 | [YuMo-233/claude-critic-pipeline](https://github.com/YuMo-233/claude-critic-pipeline) | 是 |
| 本地 marketplace 清单 | `<插件仓库>\.claude-plugin\marketplace.json`（`source` 为 `./`，即仓库根就是插件本体） | 是 |
| marketplace 登记 | `~\.claude\plugins\known_marketplaces.json` 的 `haha-connectors`，`path`/`installLocation` 都指向 `<插件仓库>` | — |
| 团队台本 | `<项目目录>\.claude\team-kits\standard-kit.json` + `README.md` | 是 |

**插件化：不再靠全局 junction 分发**。一个插件（十个 agent + 三个 workflow + 三个 skill + 一个证据 MCP server）装一次全仓可用，`agentType` 必须带 `critic-pipeline:` 前缀（引擎只在插件目录里按前缀解析，不带前缀的裸名只在项目 `.claude/agents/` 里找，换仓库即报 not found）。

> 注：早期方案用 junction（`~/.claude/workflows` / `~/.claude/agents` → 项目内目录）做全局分发，但实测发现**全局 `workflows` 会被扫描、全局 `agents` 不会**，两目录待遇不一致，换仓库时 workflow 能跑、agent 找不到。插件化是修复方案。junction 免管理员可建（`New-Item -ItemType Junction`），硬链接跨盘失败、符号链接需管理员——但这些已不适用当前架构。

**marketplace 目录布局（硬约束）**：CLI 校验 marketplace 里每条 `source` 解析后的真实路径必须落在 marketplace 目录内，且**插件 manifest 的真实路径也不能越界**。曾在 marketplace 下建 `plugins/critic-pipeline` junction 指向 D 盘源码，报
`Plugin source path refused: ./plugins/critic-pipeline does not stay inside its marketplace directory`，整个插件 `failed to load`——agents / workflows / skills 一个都不注册（现象是"skill 看不到"，很容易误判成 SKILL.md 写错）。
把内部子目录改成 junction 同样不行，报 `its manifest … resolves to … outside the plugin directory`。
**正确摆法：让 marketplace 目录本身就是源码仓库**——仓库根放 `.claude-plugin/marketplace.json`（条目 `source` 写 **`./`**，不是 `.`），`known_marketplaces.json` 的 `path`/`installLocation` 都指向该仓库。一份源码、无副本、无链接。

**`source` 必须带 `./` 前缀（硬约束）**：桌面端（cc-haha）用 zod schema 校验 marketplace 清单，条目 `source` 走的是 `const RelativePath = lazySchema(() => z.string().startsWith('./'))`（`src/utils/plugins/schemas.ts:162`），写 `.` 直接校验失败 → 整个 marketplace 解析不出来 → 插件面板报「这个插件没有可用描述」+「`Plugin critic-pipeline not found in marketplace haha-connectors`」，技能/Agents/MCP/Hooks 统计全 0。**要命的是 `claude plugin validate` / `plugin list` / `plugin marketplace update` 对 `.` 一律放行**——CLI 全绿而桌面端全红，两个加载器校验口径不同，别拿 CLI 通过当结论。判据：改完在桌面端插件面板眼见 4 agents + 2 skills 才算数。

## 代价与已知限制

- **不是全自动闭环**：workflow 结果回不到队友，必须经调度员每轮手动转。这是"团队管干活 + workflow 管挑刺"组合的固有代价，换取挑刺环节的绝对独立性。
- **judge 不新增 findings**：分片判卷 schema 里物理上没有新增缺陷的字段；汇流判卷发现的疑点只能体现在 `needEscalate` 里，交给下一轮独立 critic 核实——防止判卷在汇总环节变成第二个挑刺者。
- **汇流可能漏合并**：跨片重复只由汇流判卷按编号归组、脚本机械保留每组第一条，不做语义判断（否则汇流又会变成大输出）。宁可留下少量重复条目，也不冒撞输出上限的风险。
- **发散者只动嘴不越权**：它是唯一能报超 diff 范围问题的挑刺者，但只针对入口路径矩阵中标 `uncovered` 的路径报，且只报不修；`preExisting` 桶的处置权在用户手里。
- **升级门上限 2 路**：防止高风险判定失控刷 agent。
- **workflow 需用户显式授权才能运行**（用户说"跑 workflow"/"ultracode"或直接点名）。写好了不等于会自动跑。

## 验证记录

**已实测通过**（2026-11-24）：

- 插件签名校验：`claude plugin validate` 通过（`$schema` / `displayName` 运行时认不得，必须删）。
- 插件安装：`claude plugin install critic-pipeline@haha-connectors` 成功，写进 `~/.claude/settings.json` 的 `enabledPlugins`。
- **agentType 带前缀解析成功**：`Agent(subagent_type: 'critic-pipeline:critic-reader')` 在 chain_router（无本地 agents）里正常拉起并返回。
- **CLI 能看到插件 workflow**：`claude -p "列出 workflow"` 输出含「插件级 workflows」，与官方插件（`claude-security:scan.js`）同等待遇。
  ⚠ 但 Workflow **工具**的 name 表不含插件 workflow（见下方调用通道实测），CLI 能列出 ≠ 工具能按名字调用。
- 不带插件前缀的裸 agentType（`critic-reader`）只在项目本地 `.claude/agents/` 可见，换仓库即 not found——这就是插件前缀必须写的原因。

**StructuredOutput 故障与修复**（2026-11-24，插件 1.1.1）：

- 症状：另一会话里 5 路找茬子代理全部「已启动、无产出」，判卷也卡死。
- 根因（三轮对照实验）：同一 workflow 里，默认子代理能正常调用 `StructuredOutput`，而 `agentType` 指向带 `tools: Read, Grep, Glob` 白名单的插件 agent 时拿不到该工具。
  白名单里显式补 `StructuredOutput` 也无效；子代理自报可用工具 = 白名单里的 Read/Grep/Glob + ACP 工具，`StructuredOutput` 不在其中。
- 修复：两个 agent 的 `tools:` 白名单换成 `disallowedTools:` 禁用表（只列写/执行/派生类工具），保留只读隔离的同时让引擎继承父级工具集。版本 1.1.1。
- 注意：**插件 agent 定义在会话启动时快照**，改完必须重启会话/开新会话才生效；cache 目录里改文件对当前会话无效。
- 验证（2026-11-24，重启后探针）：新会话里 `agentType: 'critic-pipeline:critic-reader'` + schema 的探针调用成功交回
  `StructuredOutput`，**故障链路已确认恢复**。
- 端到端验证（2026-11-25，内联 script 调 `critic-round`，真实 diff = 提交 `41671ee`，传入 `projectContext`）：
  分诊判 `hotfix` → 四路 + 发散者并行全部交回 StructuredOutput → 判卷 R1 返回完整结构（0 必修 / 1 应修 / 6 小项，
  驳回 2，老毛病 3，入口路径矩阵 24，用户可达路径 24，`escalateAllowed:false` 时未触发升级门）→ 脚本后处理生成
  `handoff` 正常。**整条链已确认打通**。挑刺产出质量抽查为真（如 run-tests.bat 的 `GRADLE_JAVA_HOME` 优先级与
  Gradle 实际行为脱节、`build-release.bat` 新分支存在顺落），说明链路不空转。
- 画面档端到端验证（2026-11-25，内联 script 调 `quality-round`，真实截图 = `docs/debug_shots/acc_00`～`acc_11`
  共 12 张，基准 `vivo 相册 + Google Photos`，`depth=quick`）：基准 brief 8 维 → 取证 12 张 / `visionAvailable=true`
  → 4 路镜头 + 细节评委全部交回 → 主判卷 → 脚本后处理。8 个子代理 / 109 万 tokens / 449 次工具调用。
  最终 13 必修 / 8 应修 / 8 小项，驳回 2，抄袭未命中，取证缺口 38 条，`stopReason: continue`。
  脚本兜底按设计生效：判卷原始 6 条必修 + 7 条假达标强制转必修 = 13。**两档整链均已打通**。
- 画面档 8 维目标分由基准 brief 给出（非全部 4）：分辨率 4.5 / 界面 4.5 / 其余 4；本轮达标 3 维（分辨率 5、
  后处理 4.5、粒子 4），低于目标 5 维，最差界面与 HUD 视觉 2.5/4.5。

**插件加载失败与修复**（2026-11-25，插件 1.2.1）：

- 症状：`claude plugin list` 显示 `Status: ✘ failed to load`，两个 skill（代码档 / 画面档）都调不到。
- 根因：marketplace 下的插件入口是指向 D 盘的 junction，新版 CLI 拒绝越界 source 路径（详见上文「marketplace 目录布局」）。
- 修复：删 junction 与旧中转目录 `~\.claude\connectors\marketplace`（`cmd /c rmdir` 只删链接、不穿透），
  仓库根新增 `.claude-plugin/marketplace.json`（`source: "."`），`known_marketplaces.json` 改为指向 `<插件仓库>`。
- 结果：`claude plugin list` → `Status: ✔ enabled`、`Read from: <插件仓库>`；cache 1.2.1 的 `skills/` 含
  `critic-round` + `quality-round`；`claude plugin validate` 通过。

**调用通道实测**（2026-11-25，插件 1.2.1）：

- **args 到达脚本时是 JSON 字符串，不是对象**：直接 `args?.diff` 恒为 undefined，整条流水线只会走缺参早退。
  两个脚本顶部已统一归一（字符串则 `JSON.parse`，对象原样用），正文一律读归一后的 `A`。调用方传对象或字符串都行。
- **Workflow 工具按名字调不到插件 workflow**：`Workflow({name:'critic-pipeline:quality-round'})`、带 `.js` 后缀、
  裸名 `critic-round` 三种写法均报 `Unknown workflow … Available: deep-research`。所以 skill 里写死：
  先试名字，报 Unknown 就 Glob 到插件目录读 `workflows/*.js` 全文，作为 `script` 内联传给 Workflow 工具。
- **`scriptPath` 通道会执行且能取回结果**（2026-11-26 更正）：早前结论「取不回结果」是取值方式用错。
  `Workflow({scriptPath})` 异步启动后，**task-notification 里带完整 `result`**，并附 `outputFile`
  （`…/tasks/<taskId>.output`，内含 `{summary, workflowName, agentCount, logs[], result, workflowProgress}`）。
  `journal.jsonl` 只有 `started`/`result` 两类行、不含脚本最终返回值，但不是必需通道。
  结论：**优先走 `scriptPath`**（内联 90KB 脚本会永久占主会话历史），结果等 task-notification，不轮询 TaskOutput。
- **内联 `script` 通道执行与取回都正常**：探针子代理 `critic-pipeline:critic-vision-reader` 带 schema 成功返回，
  `TaskOutput` 可拿到 `result`/`logs`/`token`。
- **读图确认可用**：视觉挑刺角色用 Read 打开真实截图并准确描述出 1080×2340、降采样 738×1600、界面分区、配色与金额/计数文案。
- **脚本逻辑零成本干跑**：`node scripts/dryrun-quality-round.cjs <case>` 七个用例
  （normal / plagiarism / converged / stalled / noref / nocapture / lensfail）全部符合设计，含假达标封顶、抄袭阻断、停滞与三种早退。
- **仍需注意**：插件 agent/skill 定义随会话启动快照，改完必须重启会话才生效；本条的通道结论也需重启后复核一次。

**设计档落地**（2026-11-25，插件 1.3.0）：

- 脚本逻辑零成本干跑：`node scripts/dryrun-design-round.cjs <case>` 11 个用例全过——
  normal（7 维 / 5 镜头 + 细节评委 / 假达标封顶）、solo-nofeedback（3 维 / 2 镜头 / 反馈维自动关）、
  forced-dim（白名单越闸只跑 surprise-fun）、nogoal / noevidence（两条早退）、
  simfail（模拟失败 → 依赖维 no-evidence、不判 blocked）、thresholddrift（假达标封顶到 3）、
  evidenceblocked（证据造假硬阻断）、converged / stalled（收敛与停滞）、
  psych-unverified（纯情绪反馈进 unverified、豁免且不阻塞收敛）。
- `claude plugin validate` 通过；`claude plugin update` 1.2.1 → 1.3.0 成功，cache 的 `skills/` 三档齐、
  `agents/` 七个、`workflows/` 三个。
- **整链真实端到端未跑**：三个设计角色是新增 agent，需重启会话后才注册（agent 定义随会话启动快照）。
  重启后先做角色探针（`critic-design-analyst` / `critic-design-judge` + 最小 schema），再用真实数值表跑一轮。

**参考做法（事实层）**（2026-11-25，插件 1.4.1）：

- 画面档干跑 8 用例、设计档干跑 12 用例全过；新增 `researchfail` 用例专测「基准调研失败 → 不贴占位符、明示无有效基准」。
- 断言覆盖两条：参考做法只出现在未达标维（数量与低于目标维数相等）；handoff 必含可核验口径与出处。
- 本节尚未在真实基准 brief 上端到端跑过，实际措辞长度以真实 brief 为准。

**设计档降 token 改造**（2026-11-26，插件 1.7.0）：

- 新增 `critic-evidence` MCP server（零依赖 Node stdio，五工具）：`node scripts/selftest-mcp.mjs` 25 条断言全过
  （initialize 握手 / tools list / prepare_evidence 落盘与失败命令退出码 / 切片命中与无命中回清单 / 证据包缺失明确报错 /
  code_query 四种 mode / verify_anchors 通过与逐条报因 / run_task 成功与失败 / 未知工具不崩）。
- 设计档干跑 30 用例全绿（`noevidence` 断言改为 `missing args.evidenceDir`；新增「workflow 内不得出现取证 agent」
  与「镜头 prompt 必带 evidenceDir + get_evidence_slice」两条断言）。
- `claude plugin validate` 通过；`claude plugin update` 1.6.0 → 1.7.0 成功，cache `1.7.0` 含 `.mcp.json` +
  `mcp/evidence-server.mjs` + `critic-design-researcher.md`；从 cache 路径直起 server，`tools/list` 五工具齐全。
- **MCP server 是新配置，必须重启会话才注册**；agent 定义同样随启动快照。
- 真实端到端未跑，由用户重启后自跑（基线：42 子代理 / input 12,650,780 / cache 68,013,974 / output 1,535,374 /
  thinking 4,472,110 字符）。

## 相关

- `<插件仓库>\workflows\`——三档脚本本体（代码 / 画面 / 设计）。
- `<插件仓库>\agents\`——十个只读角色；`<插件仓库>\mcp\`——证据 server。
- [YuMo-233/claude-critic-pipeline](https://github.com/YuMo-233/claude-critic-pipeline)——公开仓库，插件真源。
- `.claude/team-kits/standard-kit.json`——团队台本（成员、任务依赖、循环上限）。
- `.claude/team-kits/README.md`——给人看的中文使用说明。

**判卷分片与汇流改造**（2026-11-25，插件 1.4.0）：

- 触发缺陷实证：会话 `d133c3a1-5dca-4ec6-a856-3814a3482203` 的运行 `wf_85ba1a9b-cc6`，判卷 agent transcript 末尾为
  `API Error: The model's tool call was truncated at an upstream length limit`，`error: "max_output_tokens"`，
  全程零 tool_use；同运行 8 路镜头各吐 5~9 条 findings。对照成功的 4 路运行（判卷输出 2.7 万字符）→ 规模相关。
- 三档均已改造并语法通过（`node --check` 包裹 meta 后检查）。
- 零成本干跑全绿：
  - 画面档七用例：normal→continue（驳回 3）、plagiarism→plagiarism-blocked、converged→converged、stalled→stalled、
    noref→missing args.benchmarkRefs、nocapture→missing capture evidence、lensfail→all lenses failed + insufficient-evidence。
  - 设计档十一用例：normal→continue（驳回 4 / 必修 2）、solo-nofeedback→converged、forced-dim→converged、
    nogoal→missing args.goal、noevidence→missing evidence、simfail→insufficient-evidence、thresholddrift→continue、
    evidenceblocked→evidence-blocked、converged→converged、stalled→stalled、psych-unverified→converged。
  - 代码档六用例（新增 `dryrun-critic-round.cjs`）：normal→confirmed 2 / preExisting 1（4 条同问题跨片合并成 1）、
    cleanup→2 路不开发散不升级、explicit-lenses→仅 UX 1 路、nodiff→missing args.diff、escalate→补派 1 路并入并去重、
    dropall→confirmed 0 / rejected 6。
- **未做**：真实子代理端到端复跑（分片判卷 + 汇流判卷的全链路仅经干跑 mock 验证）。需重启会话后拿真实 diff/截图再跑一轮。

**基准 brief 落盘固化**（2026-11-25，插件 1.5.0）：

- 两档脚本已落地：`BRIEF_PATH` / `refsKey` / `normalizeBrief` / `stampBrief`，新鲜度只认参考作品集合与 `projectRef` 变更，
  `origin=fallback` 一律重研，调研失败置 `briefStatus=unused` 不写回。
- 新增停因 `brief-revised`（`converged` 之后、硬阻断之前），`progressRecord` 带 `briefRevision`，旧条目缺字段不参与判定。
- 返回新增 `briefStatus` / `briefPath` / `briefRevision`；两个 SKILL.md 的 4.1 节写死读写步骤与 `.critic/` 忽略约定。
- 零成本干跑：画面档 16 用例、设计档 20 用例全过。新增 8 类固化用例：
  fresh（首研 revision=1）、reuse（复用不重研）、stale-refs / stale-version（两种过期触发重研）、
  fallback（占位重研）、partial（缺维补齐为占位）、briefrevised（修订号变更触发停因）、oldhistory（旧条目兼容）。
- **未做**：真实文件读写在真实基准上端到端复跑（读写动作在调度员侧，本轮仅经干跑 mock 验证脚本分支）。

**设计档分层适配**（2026-11-26，插件 1.6.0）：

- 起因：调用方给的 `goal` 偏宽泛（如「地图要做视觉诱饵与视线盲区」「Boss 机制要多样」「双人要有差分对等」），
  原固定七维没有对应科室 → 静默吞掉；单轮 16 个子代理、取证全量入 prompt，也临近上游长度上限。
- 三层治法：①新增只读分诊员（`critic-design-triager`，禁 Bash/联网，最多读 12 文件 × 每文件 200 行）判任务类型与维度集并把 goal 逐条归位；
  ②维度库 7 → 11（新增 level-topology / content-branching / boss-variety / coop-differentiation，各带 `minPlayers` 闸，
  prompt 写死「不报什么、交给谁」的边界）；③逐轮模式 `mode`——`history` 空为 explore、否则为 verify。
- verify 由只读核对员（`critic-design-verifier`，禁写工具但**保留 Bash** 可重跑上轮模拟复测）逐条判旧账
  four-state（fixed / still-present / worsened / untestable），并把 `changes` 映射到受影响维度；只重打涉改维与旧账所在维，
  其余沿用上轮分数（`carriedDims`），另跑定向回归镜头查新引入问题。收敛要求旧账无未修项。
- 目标覆盖：归不进维度的目标进 `uncoveredGoals`，拦住收敛（新停因 `goal-uncovered`，排在 `converged` 之后），
  可 `acceptUncovered: true` 放行；跨轮存在 `progressRecord.uncoveredGoals` 持续跟账。
- 新增参数：`type` / `scope`（切片聚焦）/ `mode` / `changes` / `prevMustFix` / `acceptUncovered`；
  返回新增 `type` / `triage` / `goalCoverage` / `uncoveredGoals` / `mode` / `verifier` / `touchedDims` / `carriedDims` / `notApplicable` 等。
- 分诊兜底：分诊未返回或非法 → `full-mixed` 全维 + `triageFallback=true`，贵但不漏；显式 `type`/`dimensions` 完全跳过分诊（跨轮回传防维度漂移）。
- 体量闸门：每维 findings ≤ 8、每片 items ≤ 24、digest ≤ 80、取证序列化 ≤ 60K（统一走 `boundedEvidence`）。
- 维度状态新增 `not-applicable`（项目没有该设计面）：不计分、不阻塞收敛、单列返回。
- 零成本干跑：设计档扩至 28 用例全过（新增 triage-map / triage-fallback / goal-uncovered / accept-uncovered / scope /
  not-applicable / cap-findings / verify-fixed / verify-still / verify-fallback）；画面档 16、代码档 6 回归通过。
- **未做**：新角色随会话启动快照，重启后需角色探针确认真实 StructuredOutput，再拿 toy fixture 跑一轮真实端到端；
  本轮全部仅经干跑验证。

**调研取数加真浏览器兜底**（2026-11-26，插件 1.8.0）：

- 起因：free-search 的 fetch 走无头抓取，被 Cloudflare 判成机器人。实测 `calamitymod.wiki.gg` 返回 103 token 的验证页壳，而本机 curl 直连 200、`browse_fetch` 1.2 秒拿到 2535 字符正文。
- 落地：新增 `critic-browse` MCP（只暴露 `browse_fetch`），`critic-design-researcher` 取数改两级（free-search 优先、被拦才降级），其余 9 个 agent 全禁该工具。
- 实测：`node scripts/selftest-browse.mjs` 11 条断言全过；批量 2 页 2.2 秒。三档干跑回归全绿（设计 30 / 画面 14 / 代码 5）；`claude plugin validate` 通过；已推送并 `claude plugin update` 到 1.8.0（需重启会话注册新 MCP）。
- **未做**：真实调研轮端到端（等用户重启后跑）。
