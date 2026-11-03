# 破坏性迁移档案

登记"改了用户数据格式、且保留了向后兼容分支"的迁移。每笔记录何时引入、兼容代码在哪、什么条件下可以删除兼容逻辑、以及删掉后需要一并清理什么。

**为什么单独建这份档案**：ADR 记录的是*决策*（为什么这么做），本档案记录的是*待清理清单*（哪些兼容代码可以删了）。有了它，迁移逻辑不会永久沉淀在代码里——版本走远之后，照着表删即可。

**每笔迁移的生命周期**：引入 → 兼容读两种格式 → （满足可删条件）→ 删除兼容分支 → 从本表移除。

| 迁移名 | 引入版本 | 判定条件 | 兼容分支位置 | 可删条件 |
|---|---|---|---|---|
| `tag-identity-v4-consolidation` | 0.6.4 (versionCode 45) | 标签 JSON 含 `imageHashes` / `hashToPathMap` / `hashToFilePathMap` / `hashToFileSizeMap` 任一 | `TagFileManager.parseTagData` + `LEGACY_MARKERS` + `flushLegacyUpgrade`；`TagData.mergeLegacy`；`data/model/TagData.kt` 的 `LegacyTagIdentity` | ≥2 个版本后 + 升级日志（`TagFileManager` "已从旧格式懒迁移"）计数为 0 + 确认无回滚需求 |
| `cloud-sync-progress-key` | 0.6.4 (versionCode 45) | 云同步进度 `config/tag_cloud_sync.json` 里出现**纯文件名** key（没有 `dir/` 前缀） | `CloudUploader.lookupRecord` 的旧 key 回退 + `migrateLegacyRecord` | ≥2 个版本后 + 用户进度文件里纯文件名 key 计数为 0（跳过路径会自动迁移，一般一两轮上传即清空） |

---

## tag-identity-v4-consolidation

**背景**：ADR 0025。标签档案原先用四个并列字段（`imageHashes` / `hashToPathMap` / `hashToFilePathMap` / `hashToFileSizeMap`）记录图片身份，合并为单一身份卡 `images: Map<hash, ImageIdentity>`。

**行为**：
- 读到旧格式文件时，`parseTagData` 就地合并进 `images`（只补缺失字段、不覆盖已有值），登记待写回。
- 单标签读路径（`readTag`）命中后写回磁盘（`notifyChange = false`，不广播内容变化）。
- 批量路径（`getAllTagsPaged`）只合并不写盘；后续任何对同一标签的单标签读会补写回。
- 旧版本 App 读新文件会丢 `images`。**回滚到 0.6.4 之前的版本前，必须备份 `YuMoBox/` 目录。**

**删除兼容分支时一并清理**：
1. `TagData.kt`：`mergeLegacy()`、`LegacyTagIdentity` 数据类。
2. `TagFileManager.kt`：`legacyAdapter`、`LEGACY_MARKERS`、`legacyPending`、`upgradeLocks`、`flushLegacyUpgrade`，以及 `readTag` 与 `writeTag` 里的相关调用。
3. `proguard-rules.pro`：`-keepclassmembers ... LegacyTagIdentity`。
4. 本表此行。

---

## cloud-sync-progress-key

**背景**：ADR 0027。云同步进度 map 的 key 从 `file.name`（纯文件名，如 `tag_1.json`）改为 `dirName/fileName` 相对路径（如 `tags/tag_1.json`），避免多目标跨目录同名互覆盖。

**行为**：
- `lookupRecord` 先查新 key，未命中时对 tags 目标回退旧纯文件名 key。
- 跳过分支命中旧 key 时调 `migrateLegacyRecord` 把记录搬到新 key 并删旧（**进度文件自愈**）。
- 上传成功后若 tags 目标有旧 key，也会被清掉。

**为什么可删**：一旦用户的 `tag_cloud_sync.json` 里不再有纯文件名 key（自愈完成），回退逻辑就是死代码，会导致将来删它时全量重传——所以在确认清空后应主动删。

**删除兼容分支时一并清理**：
1. `CloudUploader.kt`：`lookupRecord` 里的 `if (target.dirName == "tags") return config.uploadedFiles[file.name]` 回退分支；`migrateLegacyRecord` 及其调用；上传成功后 `remove(file.name)` 那行。
2. 本表此行。
