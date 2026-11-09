# CLAUDE.md（YuMoBox 项目级）

## 调试 / 测试文档入口

- **无人调试手册索引：`docs/debug_md/INDEX.md`** —— 按业务模块拆分的界面锚点、测试入口与无人调试 SOP。
  要做任何界面调试（AI 或人工），**先读这份索引**，再打开对应 `{模块}_debug.md`。
  跨模块的通用方法在 `debug_sop_debug.md`，测试框架全景在 `test_framework_debug.md`。
  （原 `docs/debug_map.md` 与 `docs/testing_handbook.md` 已并入上述文件并删除。）

## 项目约定

- 根 `CONTEXT.md` 是**纯领域术语表**（只收领域语言）；架构决策进 `docs/adr/`，编号取目录现有最大号 +1。
- 测试：三层（纯 JVM / Robolectric / Roborazzi），出口 `run-tests.bat`；AI/CI 用 `CI=1 ./run-tests.bat`。
  跑测试**永远用 `testDebugUnitTest`**（`./gradlew test` 会因 schema 只在 debug assets 而挂）。需 JDK 21。
- 提交：每轮任务完成提交 git；标题 ≤10 字，正文写详细。
- 临时产物不入库（见 `.gitignore`：构建日志、`docs/debug_shots/` 截图、`.tmp/.bak` 等）。
