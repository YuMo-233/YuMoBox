# 0027 — 全部设置云端镜像：多目标上传、白名单、相对路径进度键

## Context

ADR 0026 实现了把 `YuMoBox/tags/tag_*.json` 手动单向上传到 OneDrive。但用户其他设置仍在本地：标签分组、回收站档案、水印预设、核心配置——换机后全丢。

本 ADR 把上传范围从"只有标签"扩大到"全部用户设置"，为后续做真正的同步盘（后台自动双向，见 `docs/onedrive-sync-research.md`）打底。

## Decision

### 1. 上传目标固定为 5 个，各有明确过滤

| 本地目录 | 云端路径 | 过滤 |
|---|---|---|
| `tags/` | `YuMoBox/tags/` | `tag_*.json`（排除 `_recycle.json`） |
| `tag_groups/` | `YuMoBox/tag_groups/` | `group_*.json` |
| `tags_recycle/` | `YuMoBox/tags_recycle/` | `tag_*_recycle.json` |
| `watermarks/` | `YuMoBox/watermarks/` | `*.yumowm` |
| `config/` | `YuMoBox/config/` | **白名单**：`album.json`、`tag.json`、`theme.json`、`security.json` |

**安全红线：绝不递归整个 `YuMoBox/`** —— 该目录下可能出现 `.<私密相册>/`（`SecureModeManager` 的扫描范围含 `YuMoBox/$privateAlbumId`），递归会泄露私密照片。只上传明确列出的目录，每个都用明确过滤。

### 2. config 用白名单而非黑名单

只传 4 个真实用户设置。这样自动排除 `tag_cloud_sync.json`（同步进度，传上去会把自己的续传基线也镜像）、`migration.json`（内部迁移标记）、`collection.json`（历史残留）、`watermark.json`（死配置），以及**未来任何新增的未知文件**——白名单在结构上杜绝"新文件被意外上传"。另加一行显式守卫，即使有人误把进度文件加进白名单也永远不传。

### 3. 隐私字段原样上传（用户的明确选择）

`security.json` 含 `privateAlbumIds`（私密相册名）、`album.json` 含 `tagCoverUris`（照片 URI/路径）与可能以 `.私密相册` 为 key 的排序/列数配置。用户明确要求**原样上传，不做字段剔除**。云端这些内容是明文可读的。

### 4. 进度 key 改为相对路径，回退兼容旧格式

进度 map 的 key 从 `file.name` 改为 `dirName/fileName`（如 `tags/tag_1.json`），避免跨目录同名互覆盖。查记录时先查新 key，未命中再回退旧纯文件名（仅 tags 目标）——老用户的 `tag_cloud_sync.json` 里是纯文件名，回退让 181 个文件零重传。成功后清掉旧 key。

磁盘文件名**保持 `tag_cloud_sync.json` 不变**（改名会丢老进度）。数据类 `TagCloudSyncConfig` 改名 `CloudSyncConfig`（JSON 字段不变）。

### 5. 超过 4MB 的文件跳过并报告

`MAX_SIMPLE_UPLOAD_BYTES = 4MB`。超限文件不进 `readBytes`，计入 `oversize` 列表并展示。分片上传（upload session）留 TODO —— 当前最大文件 1.3MB（水印包），远未触顶。

### 6. 单目标失败不拖垮整体

建目录失败的目标记入 `targetErrors` 后继续下一目标；自检时列表失败同样记录。只有"连续 5 次网络失败"才整体熔断。`UploadState.Finished` 增加 `oversize` 与 `targetErrors` 两个字段。

### 7. 命名：本刀只落 CloudUploader

`TagCloudUploader` → `CloudUploader`（object）。`CloudSyncManager` 这个名字留给未来的同步盘容器（装上传器 + 下载器 + 冲突处理），**现在不建空壳**——未用的抽象是负担。名字在本文档与本 ADR 里占位。

## Considered Options

- **递归整个 YuMoBox**：拒绝。会泄露 `.私密相册/` 下的私密照片。
- **config 用黑名单（排除已知不传的）**：拒绝。将来新增文件默认会被传，风险反向。
- **剔除隐私字段再上传**：拒绝。用户明确选择原样上传。
- **现在就做 upload session 分片**：拒绝。当前无 >4MB 文件，属过度设计。
- **现在就建 CloudSyncManager 空壳**：拒绝。未用的抽象。
- **继续只传标签**：拒绝。用户要的是全部设置。

## Consequences

- 云端 `YuMoBox/` 下会出现 5 个子目录，是本地设置的完整镜像（含隐私字段）。
- 进度文件 `config/tag_cloud_sync.json` 永远不会被上传（白名单 + 显式守卫）。
- config 上传时若用户正在改设置，可能读到半写文件。按原始字节上传（保证"原样"）；torn 极罕见，且下次 `lastModified` 变化会自动重传。接受此权衡。
- 后续做下载/双向同步时，云端会有权威版本覆盖本地的风险，必须先设计三方比对与冲突策略（见 `docs/onedrive-sync-research.md` 的阶段一）。
- 本 ADR 扩展 ADR 0026；0026 的其余决定（手动触发、单向、断点续传指纹、列回只报告不删除）继续有效。
