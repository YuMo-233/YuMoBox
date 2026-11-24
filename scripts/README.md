# scripts/

## 目录结构

```
scripts/
├── debug/            # 本地调试辅助脚本（不参与构建/CI）
├── chroma/           # chroma 变体相关脚本
├── perf/             # 性能测量脚本
├── mutation_test.py
├── measure_blank_ratio.py
└── migrate_toast.py
```

### debug/ — 本地调试工具

放开发调试用的辅助脚本，不参与构建和 CI，供本机手动使用。

- `无线调试配对.bat` — ADB 无线调试二维码配对（需手机与电脑同一 WiFi）
- `重启adb.bat` — 重置 ADB 服务（优先用 PATH 中的 adb，回退脚本同级的 `adb/adb.exe`）

## mutation_test.py — 变异测试（体检单测强度）

**它回答的问题**：`CI=1 ./run-tests.bat` 绿了，那些断言真的能抓住回归吗？
变异测试的做法是「把源码改坏一点，看测试是否报错」。杀死 = 测试有效；存活 = 盲区。

### 跑

```bash
python scripts/mutation_test.py                 # 【默认快跑】只跑 git 改动沾边的目标
python scripts/mutation_test.py --target badge   # 快跑某个目标（显式）
python scripts/mutation_test.py --list           # 看有哪些目标
python scripts/mutation_test.py --clean          # 清掉持久 worktree 池
python scripts/mutation_test.py --selfcheck      # 自检 harness 判定逻辑（不跑 Gradle，秒级）
# 全量（覆盖全部目标，需要显式指定；发版前 / 改过 harness 时用）：
python scripts/mutation_test.py --target all --json report.json   # 默认 --workers auto 并行
python scripts/mutation_test.py --target all --workers 1          # 串行
```

**默认即快跑**：不带 `--target` 时，只体检被 git 改动沾边的目标；要覆盖全部必须显式 `--target all`。
输出首行形如 `[mode] quick: 3 of 28 target(s) ...` 或 `[mode] full: all 28 target(s)`，一眼区分本次覆盖范围。
`--changed` 仍可用，与不带 `--target` 等价。

耗时（16GB/20 核）：全量 `--workers auto`(=3) 冷首次 ~130s、热态 ~110-125s（串行 ~244s）；快跑单 target 秒级。

退出码：`0` 全杀死；`1` 有存活变异、有被拒变异串、**或快跑下有 SKIP/INVALID**；
`2` 环境/用法错误。

### 为什么要分包跑（提速）

单次 `gradlew :app:testDebugUnitTest` 的**固定开销**（起 JVM、连 daemon、配置、增量编译被测文件、
起测试 JVM、加载 Robolectric 框架）远大于真正跑测试的 3-5 秒。老实现「一个变异体一次 Gradle」
→ 28 目标 ×（1 基线 + 各变异体）= **106 次调用 ≈ 20-30 分钟**。

现在两处提速（默认开启）：

- **基线只跑一次**：测试代码是同一份，跑一次就等于跑 28 次。
- **打包**：把互不干扰的变异体放进一次 Gradle（`--tests A --tests B ...`），再**按 JUnit XML
  逐类**判杀死/存活（不是只看退出码）。78 个变异体 → **约 9 批**（下界 8，见下），全量从
  20-30 分钟降到 **≈ 4 分钟**。

**批内三条不冲突约束**（任一冲突则不同批）：① 源文件不同；② 测试类不同；③ **无串扰**——
若 A 的变异文件会被 B 的测试类引用，A 改坏会让 B 的测试失败 → B 被误判 KILLED（**假杀死，会
盖住真盲区，最危险的方向**）。串扰用 `build_dep_map()`（扫测试源码引用了哪些顶层符号）保守排除；
宁可多分几批，也不冒误判风险。**批数下界 = 单测试类最大变异簇**（badge 有 8 个 → ≥ 8 批）：
同一个测试类的多个变异体不能合批，因为跑一次分不清是哪个变异体导致失败。

**安全兜底**：① 某批编译错 / 没产报告 → **整批退回逐个单跑**（`INVALID` 绝不当"全批无效"丢）；
② 每批精确删除旧 XML，"缺文件=没跑"；③ `finally` 恢复全部源并做字节 idempotency 校验；
④ `classify_suite()` 是纯函数，有 `--selfcheck` 正对照。

### 快跑（默认）：只体检 git 改动沾边的目标

不带 `--target`（或显式 `--changed`）时，只看 `git diff --name-only HEAD`（+ 未跟踪）改了哪些文件，
映射到 target：源文件精确命中，或测试文件 basename 命中 `test_class` 模式（改测试=断言变了，也必须复检）。
无命中 → `[noop] quick: ... nothing inspected (0 of N targets)` **exit 0**（明确说明未检查任何目标，不静默）。
**改了 `scripts/mutation_test.py` 自身** → 打印警告（变异串可能失效，建议 `--target all`）。
`--base-ref REF` 可换对比基线（默认 `HEAD`）。

### 并行池（--workers）：把 12 批摊到多个 worktree

每批的**固定开销**（KSP 注解处理 + Kotlin 增量编译 + 起测试 JVM/加载 Robolectric）约 15s，
与批内变异数几乎无关；12 个安全批串行 ≈ 4 分钟。唯一降本是**并行重叠**：

```bash
python scripts/mutation_test.py --target all              # 默认 --workers auto = min(3, 核数/6)
python scripts/mutation_test.py --target all --workers 3  # 显式 3 路
python scripts/mutation_test.py --target all --workers 1  # 关并行（旧就地行为），全量串行
python scripts/mutation_test.py --clean                   # 清掉持久 worktree 池
```

- 每个 worker 一个独立 **git worktree**（`<repo>/.mutation_worktrees/w{i}`，已 git-ignore，
  可从 HEAD 重建），互不干扰改写源码。
- 每 worker 传**不同的 `-Dorg.gradle.jvmargs` 签名**（含 `-Dmut.worker=i`）——Gradle 按 JVM 参数
  复用 daemon，签名相同会把多个 worker 塞进同一个 daemon 串行化，签名不同才真正并行。
- worktree **跨运行持久化**：首次冷建（跑一遍全量）后 daemon 与测试缓存保持热，重复运行更快。
  每次进入前 `git reset --hard <主仓 HEAD>` 跟随主仓新提交，并镜像主仓**未提交改动**（`--changed` 才正确）；
  worktree 内 `core.autocrlf=false` 消除 CRLF 假脏（否则主仓 autocrlf=true 会让每个文件都像被改过，
  触发全量重置、砍掉增量缓存 ~25s）。
- 正确性不变：worker 复用同一个 `run_batch()`——同变异串、同串扰安全分包、同 XML 逐类判定、
  同 finally 还原+字节校验。`--workers` 只改「批在哪跑」，不改「怎么判」。
- **实测（16GB / 20 核）**：串行 244s；`--workers 3` 冷首次 ~130-155s、热态稳态 ~110-125s；
  `--workers 4` 因内存/IO 争抢反而变慢（~135-160s）。**3 路是甜点**。

### 其它开关

- `--serial`：逐变异体单独跑 Gradle（旧机制；也是批编译失败时的自动回退）。
- `--verify-batching`：**同一批变异体**先打包跑一遍、再逐个单跑一遍，**逐条 verdict 比对**，
  不等即 `exit 2`。这是打包正确性的铁证，建议改动调度算法（`build_batches` / `build_dep_map`）后跑一次。

### 加目标

在 `TARGETS` 里加一项：`source`（被测源文件）、`test_class`（Gradle `--tests` 模式）、
`mutations`（`(原文, 替换, 说明)` 三元组，原文必须唯一命中）。手写的变异比自动生成的更有价值，
因为你知道每个变异对应哪条业务规则。

### 注意

- 只跑 `testDebugUnitTest`，Robolectric 与纯 JVM 用例都能参与。
- 每次变异后立刻恢复原文件；异常/中断也不留脏改动（有 temp 备份兜底）。
- **等价变异**会显示为存活但不算盲区（改了不影响行为）。加变异时要确认它真的改变行为。
- 它验证的是**已有单测**；`rg` 数行数的 UI 验收（本仓 27 项议题里占 24 项）无法用变异测试覆盖。

### 变异串必须逐字唯一命中

`apply_mutation` 只替换**第一处**命中，所以 `count > 1` 的串会静默只测半个目标。
现在脚本把 `count > 1` 判为 **REJECTED**：不入分母、不计分，且让整轮退出码非 0（CI 会红）。
`count == 0` 仍是 SKIP（不报错，历史上靠人工单跑 `--target <key>` 核对）。
**动任何有变异 target 的源文件后，必须重跑该 target**——否则旧变异串可能不再唯一命中而悄悄失效。

### --selfcheck：变异测试的自检（不递归）

「跑变异测试的测试要不要也跑变异测试」——不递归。判杀死/存活的地基是**编译器与进程退出码**，
无限回归就断在这里（PIT / Stryker 同样不递归）。harness 补一层**正对照**，断言两个纯函数：

- `classify(returncode, out)`：单次 Gradle 结果 → pass / fail / compile-error（串行路径用）。
- `classify_suite(xml_text)`：**单个测试类的 JUnit XML** → pass / fail / skipped / missing
  （**打包路径用**；一批里某类失败、其他类仍通过，只有按类读 XML 才分得清谁被杀死）。

`--selfcheck` 用 13 条内联样本（含对抗样本），零 Gradle、秒级。判定逻辑里两处「看起来没问题」
的写法在真实输出上都是错的，自检正是为钉住它们：

- `"e: " in out`：失败测试的断言消息可含 `e: `，会把真 KILLED 误判成 INVALID。
- `"compile" in out and "failed" in out`：纯测试失败也照样打印成功的 `> Task :app:compileDebugKotlin`
  和 `> Task :app:testDebugUnitTest FAILED`，两词同现，每个真 KILLED 都会被误判。

现改为**行首匹配** `^e: ` 与任务行 `^> Task :.*[Cc]ompile.* FAILED`。

`classify_suite` 的边界：`failures+errors>0`→fail；全 `skipped`→skipped（**全跳过 ≠ 真验证**，
不能算存活）；`tests=0` / 空串 / 畸形 XML→missing（编译错不产报告，从 XML 看就是 missing）。

### 2026-11-11 首次结果（CloudStatusBadgeTest）

判定逻辑 6 个变异全部 KILLED；渲染层 `tint = theme.error → theme.primary` SURVIVED。
即：该测试类守住「返回哪个角标枚举」，完全不守「角标画成什么颜色」。

### 2026-11-14 提速结果

新增 `--changed`（日常）与打包机制（全量）。全量 `--target all` 从 20-30 分钟降到 **≈ 3分46秒**，
mutation score 与改前一致（badge 88% 含已知渲染盲区，其余 28 目标全 100%）；
`--verify-batching` 实测跨 6 个测试类 17 个变异体，**打包 == 串行，逐条一致**。
