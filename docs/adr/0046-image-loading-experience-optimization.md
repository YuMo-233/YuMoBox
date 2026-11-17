# ADR 0046：图片加载体验优化（低清只在慢路径 + 数据流下沉）

- 状态：已采纳（2026-11-17）
- 相关：ADR 0001（superseded 的自研低清层）、ADR 0034（网格 contentType 不做 Paging）

## 背景

用户要求把图片加载体感做到专业相册水平：进任意屏幕立即可见、快滚无空白、返回首页封面零等待。
排查后确认**瓶颈不在图片解码器，主要在首页数据流与"加载中即空白"**：

- 加载中的格子画的是**透明空盒**，这才是"空白"的直接来源。
- 首页 `badgeFor` 每张相册卡每次重组都跑一次全库 `filter + sort`（`相册数 × 图片数` 主线程尖峰）。
- 首页列表无稳定 key；`MainActivity.App` 巨型单 Composable 无状态隔离，任一状态变化整树重组。
- Coil 缓存完全没配（默认内存 20% / 磁盘 2% 空闲空间）；首页封面不传 targetSize → 整图解码填小卡。
- 滚动档位 HOLD/DEFERRED 期间格子不加载，快滚穿越新区后停下来"大片慢慢出图"。

ADR 0001 曾自研 72px 低清层 + 淡入，因 ①看图器主线程同步读缩略图磁盘 **卡死** ②每张图被迫"低清+高清" **双份解码浪费** 而整体回退。本次必须避开这两点，且用户明确要求**用成熟实现，不自研解码层**。

## 决策

1. **渐进显示只在慢路径做低清**：仅当清晰图约 120ms 内未到（≈Coil 内存缓存未命中/大图慢）时，
   才用系统 `ContentResolver.loadThumbnail`（API 29+，官方推荐替代已废弃的 `MediaStore.*.Thumbnails`）
   在 **IO 线程**取低清垫底，清晰图到位后 180ms 淡入。缓存命中的图清晰图先到、直接跳过低清。
   → 与 0001 的本质区别：**不无条件双份解码、不在主线程读盘**。云图（`yumocloud://`）走自身
   `CloudThumbCache`，不走此路径。
2. **滚动丝滑靠"方向内存预取"**，不靠低清：滚动时把前进 1 屏 + 回看 1 屏的缩略图预解进
   Coil **内存缓存**（与格子同 key），滚入即命中直接出图；预取成功标记"已加载"，HOLD/DEFERRED
   档据此也能秒显。内存由 Coil MemoryCache（25% 堆, LRU）兜底。
3. **数据流下沉**：首页角标计数改为 `MediaContentManager` 的 `derivedStateOf` 缓存（媒体变化时算一次，
   `badgeCountsFor` O(1)），过滤逻辑与网格共用 `filterForAlbum` 避免语义分叉；首页 items 补稳定 key；
   `AlbumsScreen` 自读相册列表（状态隔离）；首页快照解码挪到 IO 线程 + 按屏采样。
4. **缓存显式配置**：Coil 内存 25% 堆、磁盘固定 300MB。
5. **量具**：新增 `:macrobenchmark` 模块（release/benchmark 变体、5 次迭代），自定义 Trace 段
   `yumo_snapshot_to_covers` 度量"开屏快照淡出→首屏封面全显示"。

## 后果

- 冷启动「开屏→首屏封面」≈110ms（远低于 500ms 目标）；内存峰值未升反降（RssAnon max 118→78MB）。
- 快滚无空白：未到加载时机铺中性占位（`MediaPlaceholder`），不再是透明空盒。
- **画质不变**：像素画 `FilterQuality.None`、长条图 region-decode 几何计算一行未动。
- 低清占位在模拟器快滑时多显示为"占位图标"而非模糊图（格子进出太快、低清来不及取回就滚走）；
  真机滚动更慢时长停留，模糊底更常出现。这是为"不双份解码"付出的刻意取舍。
- 度量在模拟器（软渲染）仅作相对基线，绝对值以真机 release 包为准。数据表见 `docs/perf/image-loading.md`。

## 为什么不选其他路

- **迁 Glide `RequestBuilder.thumbnail()`**：一行且成熟，但会丢像素画最近邻 + 长条图区域解码，画质退化。
- **迁 Coil `AsyncImage` + `placeholderMemoryCacheKey`**：同样是放弃自绘渲染器；且 `execute()` 路径不触发
  placeholder，仍需重构渲染。
- **恢复 ADR 0001 的无条件低清层**：即已知失败模式（双份解码 + 主线程风险）。
