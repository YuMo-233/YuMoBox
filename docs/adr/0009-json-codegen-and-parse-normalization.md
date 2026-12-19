# 0009: JSON 模型默认值不得依赖 R8 —— codegen + 解析归一

**Status: accepted**

## 背景

发行版（release，`isMinifyEnabled = true`）出现"**老标签全部不显示数量、按标签筛选失效，新建标签却完全正常**"。排查结论（2026-10-15，全程在真机 + 模拟器上只读复现）：

- **R8 开启时，Moshi 反射适配器遇到"JSON 里没有的字段"不会应用 Kotlin 默认值（`= mutableMapOf()`），而是把字段留成 `null`。**
- 本会话新增的 `hashToFilePathMap` / `hashToFileSizeMap` 在老标签文件里不存在 → 解析后为 `null` → 统计与取址代码的 `.values` 直接抛
  `NullPointerException: Map.values() on a null object reference`（`FileTagRepositoryImpl$getTagStatistics` / `MainViewModel.matchesTagPath`）。
- 统计对每个标签都抛 → 数量全空；筛选地址集取不到 → 结果为空。**新标签的 JSON 里有这两个键**，所以毫无症状——这正是用户观察到的分界线。
- 属**本会话引入的 release 专属回归**：debug 与"关掉 R8 的 release"都不复现，因此此前所有测试都没抓到。

关键实验（每一步都可复现）：

| # | 实验 | 结果 |
|---|---|---|
| 1 | 真机 173 个标签文件拷到模拟器 + debug 版 | 数量正常 → 数据与规模无辜 |
| 2 | 同一个 release APK 装到模拟器 | 数量同样消失 → 与真机无关 |
| 3 | release 临时 `isMinifyEnabled = false` | 数量全部恢复 → **元凶 = R8** |
| 4 | R8 开 + 保留日志 | 抓到 `更新标签统计信息失败: <id>` + `Map.values()` NPE |
| 5 | 给老标签补上这两个键 / 把新标签的键删掉 | 前者不再报错、后者立刻报错 → 因果闭合 |

附带发现：`proguard-rules.pro` 的 `-assumenosideeffects class android.util.Log { v/i/w/d/e }` 会让 R8 删掉**部分** Log 调用（同一类里有的删、有的留），"真机没日志"因此不能当作"没执行"的证据，排查被严重误导。

## 决定

1. **所有 JSON 持久化模型改用 Moshi codegen**（`@JsonClass(generateAdapter = true)`）：`TagData`（含 `ReferencedTag`/`ParentReference`）、`TagGroupData`、`TagRecycleData`/`RecycleEntry`、`SecurityConfig`、`AlbumConfig`、`OrientationGridColumns`、`ScrollPosition`、`SortConfig`、`RandomConfig`、`TagConfig`、`WatermarkConfig`、`ThemeConfig`、`MigrationConfig`、`ReleaseCachePayload`（含 `ReleaseInfo`）。更新检查的 GitHub Releases 响应模型 `ReleaseDto` / `ReleaseAssetDto` 也使用 Moshi codegen。生成的适配器**静态调用**合成构造器，R8 看得见、不会改坏默认值。
2. **解析后归一**（`normalizeAfterParse`）：`TagData` / `TagGroupData` 在反序列化后立即把可能为 `null` 的集合/Map 补成空集合；实现用 `as Any?` 中转，避免编译器把"非空类型 == null"判成恒假而优化掉兜底。
3. **解析入口唯一化**：`TagFileManager.parseTagData()` / `TagGroupFileManager.parseTagGroupData()`；业务代码不得再直接写 `moshi.adapter(...).fromJson(...)`。今后新增解析点自动带上归一层。
4. **不单独回填老档案**：读取端已归一，缺失字段在"该标签被写回"时自然补齐（Moshi 不序列化 null，所以**修好之前**写回连键都不会写——这也是为什么 tag_60/tag_10 被应用写过仍是 17 个键）。
5. **release 日志规则收敛为"只删 `v/i/d`，保留 `w/e`**"：线上排障需要能看到异常与告警。
6. **发布前必跑"老档案 + release 包"冒烟**：标签数量、按标签筛选、日志无 NPE。本次验收用模拟器 + 173 个真实老标签完成（另有正反向对照：改键后数量恢复、删键后立刻报错）。

## 关键取舍

- **为什么两层都做（codegen + 归一）**：codegen 治本（消除反射，注解是逐类的，漏一类不至于崩），归一是数据边界的保险（任何解析路径、任何将来忘记注解的模型都不会把 null 漏给业务代码）。两者叠加成本约 30 行 + 一个 kapt 依赖。
- **为什么不保留 moshi-kotlin 之外的做法**：保留 `moshi-kotlin` 作为**兜底**适配器（未注解的模型仍走反射）——移除它可省约 2~3MB，但需要先审计"所有 Moshi 用例都已注解"，另案处理。
- **为什么不回填老档案**：功能收益为 0（读取已归一），代价是全量重写用户的真实标签文件，风险与收益不对称。
- **为什么不关掉 R8**：R8 带来的体积与启动收益是 ADR 0005 的既有决定；"R8 会改坏反射默认值"这件事应当由 codegen 解决，而不是放弃收缩。
- **被否选项**：
  - 只做读取端归一 —— 反射依赖仍在，下一类问题还会以别的形式出现；
  - 只做 codegen —— 漏注解的模型仍会走反射，且没有数据边界保险；
  - 只修数据（回填字段）—— 纯治标，且新增字段时必然复发。

## 同级决策与影响

- 这条结论对"**R8 + 反射适配器**"这一组合普遍成立：任何**新增的、带默认值的、非可空集合/Map 字段**，在遇到"缺该字段的老文件"时都会变成 `null`。新增字段时要同时问一句"老文件没有它时会怎样"。
- **R8 keep 规则必须配套**：生成的适配器由 Moshi 按类名查找，故保留
  `-keep class **JsonAdapter { <init>(...); }` 与 `-keepnames @com.squareup.moshi.JsonClass class *`。
- 词汇沉淀见 `CONTEXT.md`：**解析归一**、**默认值陷阱**。
