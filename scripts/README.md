# scripts/

## mutation_test.py — 变异测试（体检单测强度）

**它回答的问题**：`CI=1 ./run-tests.bat` 绿了，那些断言真的能抓住回归吗？
变异测试的做法是「把源码改坏一点，看测试是否报错」。杀死 = 测试有效；存活 = 盲区。

### 跑

```bash
python scripts/mutation_test.py --list          # 看有哪些目标
python scripts/mutation_test.py --target badge  # 跑某个目标
python scripts/mutation_test.py --target all --json report.json
python scripts/mutation_test.py --selfcheck     # 自检 harness 判定逻辑（不跑 Gradle，秒级）
```

退出码：`0` 全杀死；`1` 有存活变异或有被拒变异串；`2` 环境/用法错误。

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
无限回归就断在这里（PIT / Stryker 同样不递归）。harness 只补一层**正对照**：
`classify(returncode, out)` 是纯函数，`--selfcheck` 用 6 条内联样本（含 2 条对抗样本）断言它把
pass / fail / compile-error 分对，零 Gradle、秒级。

判定逻辑里两处「看起来没问题」的写法在真实输出上都是错的，自检正是为钉住它们：

- `"e: " in out`：失败测试的断言消息可含 `e: `，会把真 KILLED 误判成 INVALID。
- `"compile" in out and "failed" in out`：纯测试失败也照样打印成功的 `> Task :app:compileDebugKotlin`
  和 `> Task :app:testDebugUnitTest FAILED`，两词同现，每个真 KILLED 都会被误判。

现改为**行首匹配** `^e: ` 与任务行 `^> Task :.*[Cc]ompile.* FAILED`。

### 2026-11-11 首次结果（CloudStatusBadgeTest）

判定逻辑 6 个变异全部 KILLED；渲染层 `tint = theme.error → theme.primary` SURVIVED。
即：该测试类守住「返回哪个角标枚举」，完全不守「角标画成什么颜色」。
