# ADR 0049：详情页解码链路——统一可取消队列 + 进度层淡出 + 档位纯函数化

- 状态：已采纳（2026-11-18）
- 相关：ADR 0016（视口保真换图）、ADR 0039（查看器纯策略拆分）、ADR 0046（图片加载体验总体方案）、ADR 0047（HOLD 卸负载）

## 背景

用户要求按 vivo 相册技术文档改造图片加载性能，其中详情页部分要求：
「进入任意屏幕后用户立即看到内容，没有任何加载等待感」+「进度层淡出约 200ms」。

改造前详情页的实况（`PhotoViewerActivity.kt`，约 2870 行）有四个地方各开裸 `Thread{}` 解码：

| 路径 | 触发 | 问题 |
|---|---|---|
| `loadHighResolutionVersion` | Coil 预览图 `onSuccess` 后 | 无取消 |
| `loadUltraHighResolutionImage` | `PhotoViewHolder.init` 里 `postDelayed(2000)` | 无取消 |
| `requestDeepDecode` | 缩放越过超限区 | 无取消，靠 `deepDecodeInFlight` 去重但跨页不复位 |
| 标准图路径 | 普通分辨率 | 走 Coil，正常 |

具体缺陷：

1. **无取消**：翻页离开后线程照跑，只在 UI 线程靠 `isAttachedToWindowCompat()` 丢弃结果。
   连翻十张 = 十串没人要的解码在抢 CPU 带宽，正是"翻页后新图出得慢"的直接原因。
2. **无并发上限**：同一张图可能同时触发两条路径（预览后的高清 + 2 秒后的超清），
   叠加 ViewPager2 的相邻页预绑定，线程数不受控。
3. **OOM 接不住**：原来写 `catch (e: Exception)`。`OutOfMemoryError` 是 `Error` 不是 `Exception`，
   接不住 → 直接崩。
4. **无进度层**：只有 Coil 的 `placeholder(R.drawable.media_placeholder)`，图片上屏时占位图
   直接消失，末帧硬切。

## 决策

### 1. 所有后台解码走 `ViewerDecodeQueue`（`feature/viewer/ViewerDecodeQueue.kt`）

- 固定 **2 线程池**（不是 CPU 核数）：详情页一次只看一张图，并发多了只是抢内存带宽，
  反而拖慢当前这张。与网格的 `DecodeThrottle`（按滚动态收放）是两套不同场景。
- **每 holder 一个可取消令牌**：`PhotoViewHolder.setCurrentUri()` 里换新令牌，
  旧令牌随即失效（`onViewRecycled` 也取消）。深解码按 `PhotoView → Token` 的弱表查同一代令牌，
  不必维护第二套代际。
- **协作式取消**：系统级解码（`BitmapFactory` / `BitmapRegionDecoder`）不可中断，
  所以取消不去掐线程，而是保证 ① 排队中的任务开工前发现已取消就直接返回；
  ② 已开工的任务解完后发现已取消就丢弃结果、不投递主线程。代价是线程仍会白跑完当前这一张（无法避免），
  收益是"翻页后旧解码不刷屏"与"不回主线程做无用功"。
- **OOM 兜底**：`catch (OutOfMemoryError)` → 记日志 + 返回 `null` → 调用方保持当前图不换
  （"解不动就继续看旧的"，与文档 §5.8「放弃显示是可控降级」一致）。

### 2. 进度层淡出（`feature/viewer/ViewerProgressOverlay.kt`，文档 §5.4）

- 布局 `item_photo_view.xml` 加居中 `ProgressBar`（id `viewer_progress`，深色半透明白）。
- `show()`：绑定时立即可见、不透明。
- `fadeOut()`：200ms 线性 **1 → 0.1**。**终点不是 0**：最后一帧仍有极淡残影，
  视觉上像自然消散而不是"啪"地消失。动画结束才 `GONE`。
- 幂等：已在淡出不重启动画，防快速来回翻页时抖动。
- 刻意不接 `AppMessageBus`：这是"这一屏的加载态"，不是全局提示条（符合 CLAUDE.md 的提示条单一出口）。

### 3. 档位阈值纯函数化（`feature/viewer/ViewerLevelPolicy.kt`，延续 ADR 0039 范式）

把散在四条路径里的数字搬成纯函数，**数值与原实现逐一等价**：

- `baseDecodeEdge(w, h)`：整幅打底长边分档（普通 3072 / 超大 6144 / 长条 4096 / 长条超 8192 用 6144 /
  超长条超 12288 用 8192）。原方法体里的 when 分支原样搬运，改动数值会立刻被单测拦下。
- `progressAlpha(fraction)`：淡出曲线，起点 1、终点 0.1。
- `shouldPreferRegion(pixelRatio)`：**屏幕上每个源图像素已被放大到超过 1 个屏幕像素**时
  才认为该走区域解码。未放大时整幅打底足够，不值得多开一条链路。
- `isDecodeGoodEnough(decodedEdge, sourceEdge)`：达到源图九成即视为够清晰，不重复解。

### 4. 大文件安全下限保留并集中

所有整幅解码的 `inSampleSize` 取 `maxOf(画质档采样, LargeImageGate.sampleSizeFor(...))`。
这是 ADR 0046 已引入的 `LargeImageGate`（文档 §5.8 大文件硬门槛），本轮把详情页三条路径全部接上，
之前只有两条。普通照片两者相同，**不会降质**。

## 后果

- **正向**：
  - 翻页离开后不再有一串无人要的解码抢 CPU，相邻页出图更快。
  - OOM 从"直接崩"变成"保持当前图"，与文档的"可控降级"对齐。
  - 进度层 200ms 淡出，图片上屏不再是占位图硬切。
  - 档位阈值可单测、可变异（4 个变异体全部 KILLED）。
- **负向 / 取舍**：
  - 取消是协作式的，已开工的那一张仍会解码完（系统解码不可中断）。这是与文档自绘引擎
    （可中断原生解码）的**架构性差异**，无法在本项目消除。
  - 未实现文档的**瓦片金字塔 / 区域解码 / 逐帧纹理上传配额**。原因：本项目详情页是
    `PhotoView`（第三方 View）持有单张整幅 Bitmap，改造它等于重写整个查看器；
    而文档的可中断区域解码依赖厂商私有解码器（闭源，ADR 0046 已记录不可用）。
    本轮取的是"整幅 + 采样 + 视口保真替换"的成熟路线，覆盖绝大多数看图场景。
  - 未实现**双遍绘制去重合 / 系统毛玻璃**：前者是相册切换动画的自绘蒙层，后者是 vivo 私有能力，
    本项目均无对应场景。

## 不变量（验收红线）

- 画质不降：`baseDecodeEdge` 逐值等价原实现；`LargeImageGate` 只对超预算巨图生效，
  普通照片采样倍数不变。
- 内存不升：无新增全局缓存；解码队列的线程数比原来更少（原来可无限起，现在限 2）。
- 功能不退：缩放/旋转/编辑/云图原图回退/像素画滤镜/视口保真全部保持。
