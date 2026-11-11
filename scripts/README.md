# scripts/

## mutation_test.py — 变异测试（体检单测强度）

**它回答的问题**：`CI=1 ./run-tests.bat` 绿了，那些断言真的能抓住回归吗？
变异测试的做法是「把源码改坏一点，看测试是否报错」。杀死 = 测试有效；存活 = 盲区。

### 跑

```bash
python scripts/mutation_test.py --list          # 看有哪些目标
python scripts/mutation_test.py --target badge  # 跑某个目标
python scripts/mutation_test.py --target all --json report.json
```

退出码：`0` 全杀死；`1` 有存活变异；`2` 环境/用法错误。

### 加目标

在 `TARGETS` 里加一项：`source`（被测源文件）、`test_class`（Gradle `--tests` 模式）、
`mutations`（`(原文, 替换, 说明)` 三元组，原文必须唯一命中）。手写的变异比自动生成的更有价值，
因为你知道每个变异对应哪条业务规则。

### 注意

- 只跑 `testDebugUnitTest`，Robolectric 与纯 JVM 用例都能参与。
- 每次变异后立刻恢复原文件；异常/中断也不留脏改动（有 temp 备份兜底）。
- **等价变异**会显示为存活但不算盲区（改了不影响行为）。加变异时要确认它真的改变行为。
- 它验证的是**已有单测**；`rg` 数行数的 UI 验收（本仓 27 项议题里占 24 项）无法用变异测试覆盖。

### 2026-11-11 首次结果（CloudStatusBadgeTest）

判定逻辑 6 个变异全部 KILLED；渲染层 `tint = theme.error → theme.primary` SURVIVED。
即：该测试类守住「返回哪个角标枚举」，完全不守「角标画成什么颜色」。
