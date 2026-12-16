# 0001: 统一缩略图层级 + 渐进显示图片加载

**Status: superseded（2026-09-11 整体回退，见文末；2026-11-17 由 ADR 0046 取代方向）**

网格/封面的图片此前全部直接走 Coil 全量采样解码到目标尺寸。Coil 默认内存缓存（约 25% 堆）在穿越数千张的大相册时被 LRU 逐出，滚回旧区域后重新整图解码，造成"闪白/回滚后图片丢失"；同时 `SimplifiedImageLoaderHelper` 维护着第二套 30% 堆 LruCache + 200MB 磁盘缓存，但网格路径从不读它（孤儿缓存），启动预加载等于白热。详情页首屏多张图片同时首次解码，进入时"慢慢露出"。

初版方案（已回退）：新增独立缩略图层级——72px 自解码小图，key = `uri`（跨页面统一共用），独立 LruCache 常驻内存。所有 `PixelArtAsyncImage` 渲染先显示缩略图，清晰图到位后约 180ms 淡入替换。

初版"为什么自解码小图而不是别的方式"：跨页面需要统一的 key；Coil placeholder 要求同步 drawable 无法复用磁盘小图；MediaStore 系统缩略图取材质量参差；GPU 高斯模糊滚动有重绘成本。

初版缓存预算重分配：Coil 内存缓存 25%→30%、磁盘缓存 500MB 上限；孤儿 LruCache 瘦身。

## 回退（2026-09-11）

低清缩略图层级移除，原因：
1. **大图卡死**：`PhotoViewerActivity` 主线程同步调 `ThumbnailCache.peek`（含磁盘 IO），大图场景逐页 bind 触发明显卡顿/无响应。
2. **舍本逐末**：默认每张图"先低清后高清"双份解码，且静止/能直接高清的图也被迫走低清，纯属浪费。

保留下的部分（与低清无关、仍有效）：
- Coil 内存缓存 25%→30%、磁盘 500MB 上限（更大预算缓解 LRU 逐出导致的回滚闪白）。
- 首页封面补 `targetSize`（原封面不传 size 会整图解码，内存大头且慢）。
- 详情网格"滚动静止预取上下 2 屏清晰图"（AlbumDetailGrid.AlbumGridPreloader，Coil WRITE_ONLY 写缓存，与格子加载同 key）。

网格/封面现回到纯高清直载：PixelArtAsyncImage = Coil execute 解码到格尺寸 + Canvas 自绘（像素画 FilterQuality.None），不再有中间低基层。

> **后续变化（ADR 0052 决策 7）**：网格/封面这一档缩略图改为直读字节 + 系统 `BitmapFactory`（`FastLocalThumbDecoder`），不再走 Coil execute。仍无中间低基层，故本条「不做低清层」的结论不变，仅解码入口已换。