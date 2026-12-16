# 加载态 / 占位 / 骨架

> 关注点：图片未加载出来前不能是纯白/透明空洞，要有占位或微动效，绝不白屏。
> 优先级：P1　｜　依赖：无　｜　触架构：否

## 问题

1. **零骨架屏**：全仓无 `shimmer` / `skeleton`（0 命中），无 `InfiniteTransition` 用于加载（`rememberInfiniteTransition` 仅 `SimplifiedImageCard.kt:423` 用于临时刻边框）。
2. **占位极粗糙**：
   - `SimplifiedImageCard.kt:606` 的 `PlaceholderContent()` 是**完全透明空 Box** —— 加载时就是一块空白。
   - `LoadingPlaceholder()`（`:614`）仅一个 `VideoFile` 图标。
   - Coil/Glide 的 `placeholder` 多处用 `R.drawable.ic_launcher_foreground`（**应用图标**当占位，很出戏）。
3. **无渐进式加载**：网格图片无「先模糊/低清后清晰」；`PhotoViewerActivity` 有 0.85→1 缩放淡入（`FilterCrossfadeBitmapDrawable`）但仅全屏页。
4. 图片库双轨：Coil 为主（`PixelArtImage.kt:190 PixelArtAsyncImage`）+ Glide 遗留（`SimpleImageEngine.kt`、`PhotoViewerActivity.kt`），占位策略不统一。

## 期望

1. **统一占位组件**：抽一个 `MediaPlaceholder`（中性底色 + 图标/微光），替换透明空 Box 与「应用图标当占位」。
2. **网格加载淡入**：Coil 已有 `crossfade` 能力（`rg crossfade` 命中 5），确认网格图片启用淡入，避免硬跳。
3. **骨架屏仅在会明显等待处**（如云媒体列表首屏）：用 `rememberInfiniteTransition` 做轻量 shimmer，不做全站。
4. 占位色取主题 `surfaceVariant`，跟随主题。

## 边界与确认项

- 骨架屏是**装饰性微动效**，只在首屏/远程加载用，避免过度动画影响性能。
- 不改图片加载逻辑与缓存策略（那是 `list-performance.md` 的范畴）。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **不再用应用图标当占位**（当前 8 处 `placeholder(R.drawable.ic_launcher_foreground)`，主要在 `PhotoViewerActivity.kt`）：
   ```bash
   rg -o 'placeholder\s*\(\s*R\.drawable\.ic_launcher_foreground' $PKG --glob '*.kt' | wc -l
   ```
   期望：`= 0`（当前 8）
2. **透明空占位已替换**（`PlaceholderContent()` 当前是 `Box(modifier = Modifier.fillMaxSize())` 空盒子）：
   ```bash
   rg -n 'private fun PlaceholderContent' $PKG/ui/components/SimplifiedImageCard.kt -A3 \
     | rg -c 'Box\(modifier = Modifier\.fillMaxSize\(\)\)'
   ```
   期望：`= 0`（空 Box 占位被替换为可见占位）
3. **统一占位组件存在**：
   ```bash
   rg -l 'fun MediaPlaceholder' $PKG/ui
   ```
   期望：输出 1 个文件路径
4. **至少一处真实 shimmer**（若纳入云媒体首屏）：
   ```bash
   rg -n 'rememberInfiniteTransition' $PKG/ui --glob '!**/SimplifiedImageCard.kt' | wc -l
   ```
   期望：`≥ 1`（若不纳入则记为 0 并说明）
5. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
