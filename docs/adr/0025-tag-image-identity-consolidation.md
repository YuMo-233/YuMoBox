# 0025 — 标签图片身份合并为单一身份卡 images

## Context

标签档案（`YuMoBox/tags/tag_{id}.json`）用四个并列字段记录"一张图的身份"：

```kotlin
imageHashes: Set<String>              // 内容哈希
hashToPathMap: Map<String,String>     // hash → content:// 媒体ID
hashToFilePathMap: Map<String,String> // hash → /storage 文件路径
hashToFileSizeMap: Map<String,Long>   // hash → 文件字节大小
```

同一条身份要在四本账里各查一次，读写点散落在 14 个文件。这套拆分是 ADR 0006 决定的，当时的理由是"标签文件是用户数据，格式破坏的风险远高于收益；并列字段'缺即未知'，可各自独立演进"。

真实数据（174 个标签文件）显示这个理由没有兑现：

- 7941 条身份里 **7939 条只有媒体ID 地址，0 条只有文件路径**；
- `hashToFilePathMap` / `hashToFileSizeMap` **只有 2 个标签**有值——回填几乎没跑过；
- 四个结构的键集合完全一致（+7941/-7941 零差），"独立演进"从未发生。

同时，下一步要接 OneDrive：云端地址会成为第五本账。五本并列字段的维护成本与出错面（漏查一本就静默错图）已经超过一次格式升级的代价。

## Decision

### 1. 合并为单一身份卡 `images: Map<hash, ImageIdentity>`

```kotlin
@JsonClass(generateAdapter = true)
data class ImageIdentity(
    var uri: String? = null,   // 媒体ID 槽（content://）
    var path: String? = null,  // 文件路径槽（/storage、file://）
    var size: Long? = null     // <=0 视为未知
)
```

磁盘 JSON 变成 NBT 式嵌套，hash 作键：

```json
"images": {
  "ac63d05e...": { "uri": "content://media/external/images/media/1000058628" },
  "8f86cb52...": { "uri": "content://...625", "path": "/storage/.../a.jpg", "size": 102400 }
}
```

`hash` 作 key 保 `contains` 等查询仍是 O(1)，与旧 `imageHashes.contains` 等价。`imageHashes` 降级为只读访问器 `images.keys`。

**`mediaPaths` 保留不动**：现存 61 条全是"算不出内容哈希的视频"的 `content://video` 地址，没有 hash，塞不进 `images`；等视频封面帧 dHash 回填后自然清空。

### 2. 懒迁移，单向升级

- 读到旧格式（含四个旧键任一）时，就地 `mergeLegacy()` 合并进 `images` 并标记待写回。
- 写回只发生在单标签读路径（`readTag`）；批量路径（`getAllTags` 走 `getAllTagsPaged`）只合并不写盘，避免启动期对全部标签做无谓改写。
- 升级写 `notifyChange = false`：格式变化不是内容变化，若广播会让 174 次升级反复击穿筛选/统计缓存。
- 判旧用"任一旧键存在"而非"缺 images"，可兜住 `images:{} + 旧键` 的半升级文件。
- **不保降级**：旧版本 App 读新文件会丢弃 `images`（与 ADR 0009 记录的缺字段行为一致）。

## Considered Options

- **保持四个并列字段**：拒绝。等于维持"四本账各查一次"的现状，OneDrive 接入会变成五本账。
- **`List<ImageIdentity>` 而非 `Map`**：拒绝。按哈希查询要从 O(1) 退化为 O(n)，而现有代码大量依赖 `imageHashes.contains(hash)`（PhotoViewer、TagRepository）。
- **只加访问器、磁盘格式不动**：拒绝。代码层收敛了，但"磁盘上四本账"的问题和迁移成本留着，等于把风险推到 OneDrive 接入时。
- **双写新旧两套字段以保旧版可读**：拒绝。文件体积翻倍，两侧一致性要自己维护，收益仅是"回滚能读"——而回滚本身的代价远高于一次备份。

## Consequences

- **推翻 ADR 0006 第 29 行**的"并列字段"决策。ADR 0006 的其余部分（内容身份裁决、置信度阶梯、双地址槽、大小仅作护栏）不变；本次只改存储形态，判定语义逐条保持。
- 旧版本 App 读到新文件会丢图。换机/回滚到旧版本前必须备份 `YuMoBox/` 目录。哈希身份仍在，地址可由媒体地址校准重建，但**标签成员关系需要地址或大小才能重建**——只留哈希、两槽全空的记录无法自动找回。
- 新增 `docs/MIGRATIONS.md` 登记本笔迁移；待版本稳定后据此删除 `LegacyTagIdentity`、`LEGACY_MARKERS` 与 `mergeLegacy`。
- 顺带修一个既有缺陷：`removeAllTagsFromMedia` / `updateMediaPath` 原先只删 `imageHashes` + `hashToPathMap`，会留下 `hashToFilePathMap` / `hashToFileSizeMap` 孤儿；现在统一走 `removeImageHash()` 整卡删除。
- 标签文件在磁盘上体积略增（每张图多一层对象括号），但 `uri` 为 null 时 Moshi 省略该字段，实际增量很小。
