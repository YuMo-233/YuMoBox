# 0039：三处模块接缝收口（标签访问 / MediaStore 查询 / 查看器策略）

**Status: accepted**

## 背景

任务书外的三项深化（E/F/G）各暴露一处「知识/重复分散」的接缝，逐项独立提交：

- **标签文件访问**：13 个文件直接调 `TagFileManager`，绕开 `TagRepository`。身份合并（ADR 0025）
  后缺少单一读写入口；`TagCoverManager` 还残留读旧四本账字段 `hashToPathMap` 的死分支。
- **MediaStore 查询**：18 处 `contentResolver.query` 各自拼 projection 与 Build 分支；
  `TemporaryUriIndex` 漏了 Q+ 分支（仍读已弃用的 `_DATA`）。
- **查看器策略**：`PhotoViewerActivity` 2870 行、零测试；档位/自动播放/深解码的判定内联在
  视图代码里，无法单测。

## 决策

1. **标签访问收口**：`TagRepository` 增加整对象读写口（`getAllTagData`/`getTagData`/
   `writeTagData`/`allTagDataSnapshot`/`tagChanges`/`tagsRootDirectory`），业务层一律经仓库；
   不删 `TagFileManager`（仍是 ADR 0020 快照与文件的 owner）。`TagCoverManager` 的死分支删除。
   云组件（Uploader/Actions）构造注入 `tagRepo` 用于 cloudId 槽登记。
2. **MediaStore 接缝**：新增 `data/local/MediaStoreQueries.kt`，集中 projection 常量、
   `selectionFor`/`temporarySelection` 的 Build 分支、cursor→id 解析。**只迁 2 处**
   （`FileOperationManager.queryMediaIdByPath`、`TemporaryUriIndex`），其余 17 处留待后续。
3. **查看器策略**：新增 `feature/viewer/ViewerPolicy.kt` 纯函数（档位阈值、深解码护栏、
   像素化过渡、入场页自动播放），Activity 只调用、不搬视图层。**不合并深解码旧轨道**
   （`loadUltraHighResolutionImage` 保留）。

## 备选方案

- **标签**：只禁直连不补接口 → 业务层仍需整对象操作，无入口。补接口（采纳）成本低、可编译期验证。
- **MediaStore**：一次迁完 18 处 → 改动面大、难逐处验证；先迁 2 处验证形状（采纳）。
- **查看器**：顺带合并深解码双轨 → 会改变解码行为，需真机逐项验证；本轮只抽纯策略（采纳）。

## 后果

- `TagFileManager.` 在 `app/src/main` 只剩 `data/model/`、`data/repo/` 内部使用。
- 查询与策略的判定变成可单测纯逻辑：`TagRepositoryDataTest`、`TagAddressReconcilerTest`、
  `MediaStoreQueriesTest`、`ViewerPolicyTest`；变异目标 `tag_address_reconciler`、
  `viewer_policy` 均被杀死。
- 深解码双轨、其余 17 处查询属未处置项，登记为后续批次。
