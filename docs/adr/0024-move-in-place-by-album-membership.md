# 0024 — 移动按相册成员关系决定是否乐观移除；MediaStore 删除先于扫描

## Context

跨相册移动时，`CopyMoveOperations.performMoveOperation()` 在文件 IO 开始前无条件调用 `removeImagesFromView(imageIds)`，并把这些 id 放进 `pendingOperationImageIds`，随后整库重扫时 `AlbumLoadManager` 再用 pending 集合过滤一次。这个"立即消失"的反馈是为普通相册 A→B 设计的：图片确实已经离开 A，早一帧消失能立刻告诉用户"它走了"。

但它被套用到了所有相册上。而"所有"（`id = "all"`）的成员定义是"全部图片 + 视频 + 私密图"，移动只是换了文件夹，图片依然在集合里。于是图片被凭空藏起来，直到整库重扫完成才回来——消失时长等于文件移动耗时 + 全量重扫耗时，不是任何固定动画时长。用户看到的是"移动后图片暂时消失"。

「视频」相册、包含目标相册的分类相册同理。标签虚拟相册不同：它按图片地址匹配，移动会换地址，图片是真的离开。

顺带查出两个缺陷：

1. `removeFromMediaStore` 按 `DISPLAY_NAME + SIZE` 模糊删除。移动会重建 MediaStore 记录，新记录同名同大小，这条删除会把刚写入的新记录一并删掉。现在没炸只是因为 `scanFile` 是异步的，删除常常跑在插入之前——纯属时序侥幸。
2. 移动角标 `movedImageNames` 按文件名匹配，但目标重名时实际写入的是 `name(1)`，角标匹配不上。

## Decision

### 1. 是否移除由成员关系决定（新增 `media/AlbumMembership.kt`）

```kotlin
fun staysInAlbum(currentAlbum, imageAlbumId, targetFolderName, groupedChildIds): Boolean
```

- `all` / `video` → 永远保留
- `grouped` → 目标文件夹在 `groupedAlbumChildIds` 内才保留
- `tag_*` → 永远移除（按地址匹配，地址必然变化）
- `screenshots` / `screen_recordings` → 用 `AlbumProjection` 的文件夹启发式判断目标是否仍属该类
- 其余 → `imageAlbumId == targetFolderName`

只有"不保留"的图片才 `removeImagesFromView` + `addPendingOperationImageIds`；"保留"的图片加入 `movingInPlaceImageIds`，卡片右上角显示旋转圈，移动成功后变为移动角标。

目标文件夹名取 `File(targetPath).name.removePrefix(".")`：私密目录带 `.` 前缀，而 `ImageItem.albumId` / `Album.id` 不带，必须先归一。

不能拿 `Album.id` 直接比：新建自定义相册的 id 是 `custom_<timestamp>`，而扫描后的相册 id 是 `BUCKET_DISPLAY_NAME`；只有文件夹名是稳定的共同口径。

### 2. 移动期间保留旧条目（`AlbumLoadManager.carryOverMovingInPlace`）

MediaStore observer 在移动中途就可能触发重扫。此时新记录可能还没写入，直接替换列表会让原地移动的图片掉一下。重扫时把"上一版存在、新版缺失"的原地移动条目按原索引补回，等移动完成后的刷新再换成新记录。若新版已出现同名同大小的新记录则不再补回，避免重复。

### 3. MediaStore 删除先于扫描，且按 uri 精确删

> ⚠ **本决定已被 [0025](0025-rename-keeps-media-record.md) 取代。** 在 Android 11+ 上，`renameTo` 经 FUSE 会把登记跟到新位置，此时按源 `uri` 删除会连新文件一起删。现改为：rename 成功分支在 Q+ 上**不删**源登记，仅 ≤P 保留删除。本节下方「时序侥幸」的归因亦不准确——旧代码没炸的真实原因是 `SIZE=0` 条件失效（详见 0025）。

`moveFileWithMetadata` 的三条分支统一为：**先删源记录 → 再扫描新文件 → 最后修正时间戳**。

- 先删后扫：否则同名同大小的新记录会被当成旧记录删掉。
- 删除改精确：`content://` 直接按 uri 删；拿不到 content uri（私密文件 `file://`）时按路径查 `_ID` 再删，查不到就跳过。同时修正原来只查 `MediaStore.Images`、漏掉视频的 bug。
- `updateMediaStore` 改为 `suspend`，用 `CompletableDeferred` 等待 `scanFile` 回调（2s 超时兜底）。等待是为了让调用方的重扫能拿到新记录；超时则按"已尽力"继续，绝不无限阻塞。并行移动因此变成"挂起等待"，不会串行，总耗时约等于最慢单文件。

### 4. 角标用最终文件名

`OperationResult` 增加 `finalNames: Map<String, String>`（key = 原 `image.id`）。移动成功时同时登记原文件名与最终文件名，重名场景下角标也能对上。

## Considered Options

- **只给"所有"相册加特判**：拒绝。视频、分类相册有同样问题；一个 `when` 就能覆盖，没必要留下已知缺陷。
- **所有相册都去掉乐观移除**：拒绝。普通相册 A→B 的即时反馈是原设计意图，去掉等于把体验改差。
- **只加消失动画/延长延迟**：拒绝。问题不是动画时长，是图片被错误地移出了本不该移出的相册。
- **不等待扫描，只靠 observer 二次刷新**：拒绝。这会让"不再消失"不彻底——旧 `uri` 已失效、新记录未建立，中间约 1 秒会缺图。
- **按 `Album.id` 比较目标相册**：拒绝。新建相册 id 是 `custom_*`，与移动后的 `albumId`（文件夹名）不一致，会误判为"离开"。

## Consequences

- 新增一处"相册归属"判定。相册成员规则若变化（例如新增聚合相册类型），必须同步更新 `AlbumMembership` 与它的单测。
- 移动总耗时增加，上限为每个文件 2s 的扫描等待。批量移动时取最慢的那个，不会累加。
- 移动后 `ImageItem.uri`/`id` 仍会变化，卡片会重新解码一次，可能出现极短占位——这是 Android 移动的固有代价，由旋转圈与角标覆盖观感。
- 标签虚拟相册移动后仍会暂时离开（按地址匹配的必然结果），不在本次修改范围。
