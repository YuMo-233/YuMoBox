# ADR 0058：区域瓦片与整幅解码共用一份「来源」，升原图时整份替换

- 状态：已采纳（2026-12-17）
- 相关：ADR 0056（高清图到位时画布切换与锚点保持）、ADR 0049（详情页解码）、ADR 0051（首帧占位模糊与位图升级）

## 背景

云图从缩略图升到高清原图之后，画面「只剩左上角一块」：四象限的田字格只剩左上那一坨，其余三块不见。

ADR 0056 修的是**整幅打底**那条路径（`planCanvasSwap` 的画布切换判定）。云图的「高清」实际走的是另一条：
放大到「一个源像素铺开成多个屏幕像素」时才上瓦片（`maybeLoadTiles` → `RegionTileLoader`），
用 `BitmapRegionDecoder` 只为当前可见区域解高清局部，叠在整幅打底之上。这条路径自己对「源图」有两份真相：

- 切块的几何按**缩略图**尺寸算（`sourceMeta[photoView]` 里的宽高）；
- 解码的像素从**原图**读（`openRegionDecoder` 内部再用 `cloudOriginalResolver` 换一次原图）。

于是 `(0, 0, 缩略图宽, 缩略图高)` 这一整块，在原图上只是左上角的一小块；它被归一化后铺满整幅画布，
屏幕上自然只剩左上角。比例不一致（方形缩略图 → 4:3 原图）时同样如此。「退出详情页再点进去还是坏的」
不是持久化了坏结果，而是这条链路确定性复现：只要再放大一次就重犯。

## 决策

### 1. 一份来源：`ViewerTileSource(uri, width, height)`

瓦片的几何（`TileGeometry` 用 `width/height` 算块）与解码（`openRegionDecoder` 读 `uri`）只能出自同一个
`ViewerTileSource`。「按 A 算块、从 B 读像素」这种组合不该在类型上写得出来。

### 2. 升原图是整份替换，不是换地址

`ViewerTilePlanner.upgrade(current, original)` 返回**原图来源**：宽高与地址一起换。只换地址 = 按缩略图切块、
从原图读像素。`PhotoViewerActivity.resolveSource` 是唯一解析原图的地方（拿不到就原样返回当前来源）；
`publishSource` 把新来源发布到 `sourceMeta` 并**作废旧来源的一切产物**（瓦片表、`RegionTileLoader` 解码器缓存），
再按新口径重算超限上限与瓦片请求——旧来源的瓦片留在缓存里，下次放大又是一次张冠李戴。

### 3. 深解码也认这一份来源

`requestDeepDecode` 先 `resolveSource` 再解，样本尺寸按真实尺寸算（用缩略图尺寸会误判 `sampleSize`）。
「当前位图够清晰就跳过」的判定只在来源已是原图时才成立：云图缩略图永远有一档更高分辨率没拿。
`openRegionDecoder` 不再自己找原图，只读 `source.uri`。

## 后果

- 云图升原图后，整幅打底与瓦片用同一张图、同一套几何，画面不再残缺。
- 云图的区域解码首次真正可用：几何按原图算，解出来的块也在原图坐标里。
- 要改「源图怎么定」只改 `resolveSource` 一处；解码层不再藏第二个真相源。
- 回归判据：`CloudHdTileRenderTest`（真 PhotoView + 真 `FilterCrossfadeBitmapDrawable` + 生产同款 `ViewerTilePlanner`，
  栅格化到 1080×1920 位图采样四象限中心），比例一致（4:3 → 4:3）与不一致（1:1 → 4:3）各一条，外加一条放大态
  瓦片像素对「原图直出、同倍率同焦点」参照的比对。
