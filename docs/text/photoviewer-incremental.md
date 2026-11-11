# 看图层增量优化（顶底栏 / 下滑关 / 渐显）

> 关注点：在不重写的前提下，让全屏看图页有基本操作栏、下滑关闭手势、图像渐显。
> 优先级：P1　｜　依赖：tokens-spacing-radius　｜　触架构：否
> 说明：看图层是 AppCompat + XML 的独立 Activity（`ui/components/PhotoViewerActivity.kt`，约 2200 行，ViewPager2 翻页），**不是 Compose**。本议题只做增量，不做重写（重写见 `photoviewer-compose-rewrite.md`）。

## 问题

布局 `res/layout/activity_photo_viewer.xml` 控件极少：
- `ViewPager2`（翻页，`:8`）、底部居中计数器 `image_counter`（`:14`）、右上 `btn_info`（`:29`）、信息遮罩 `info_panel_container`（`:42-84`）。
- **无顶部栏、无底部操作栏** → 分享/删除/收藏等在查看器内**不可达**，必须退回相册多选。
- **无下滑关闭**（无 drag-to-dismiss）。
- 缩放靠 PhotoView 手势；双击 3 级循环（`PhotoViewerActivity.kt:1288-1306`）。debug 包另有自绘缩放宽高控件。
- 图像切换有 `FilterCrossfadeBitmapDrawable` 交叉淡入（`PhotoViewerActivity.kt:2325+`），但首帧加载无「先模糊后清晰」。

## 期望（增量，不重写）

1. **加顶/底操作栏**：顶部返回 + 标题/计数，底部居中放 3-4 个主操作（分享 / 删除 / 信息 / 更多）；用 `activity_photo_viewer.xml` 增量加 View 或用现有容器叠加。
2. **下滑关闭手势**：`ViewPager2` 外层加 `ViewDragHelper`/自定义 `GestureDetector`，下滑超过阈值 + 速度时 `finish()`，并做透明度跟随。
3. **首帧渐显**：图片解码完成后 alpha 0→1 淡入（已有 crossfade 的可复用），避免硬跳白。
4. 视觉接 Token：圆角/间距尽量对齐 Compose 侧（如需可读 `ui/theme/Dimens.kt`）。

## 边界与确认项

- 该页是 View 体系，**无法直接用 Compose 组件**；只用 View/XML 实现，风格对齐即可。
- 下滑关闭与 ViewPager2 左右翻页的手势冲突需处理（判方向）。
- **不改任何图片解码/缩放核心逻辑**，只加 UI 层。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **顶部/底部操作栏已加**（布局或代码出现操作栏容器）：
   ```bash
   rg -n 'viewer_top_bar|viewer_bottom_bar|bottom_action|topBar' app/src/main/res/layout/activity_photo_viewer.xml $PKG/ui/components/PhotoViewerActivity.kt | wc -l
   ```
   期望：`≥ 2`（当前 0）
2. **下滑关闭手势已实现**：
   ```bash
   rg -n 'dragToDismiss|onDragClose|ViewDragHelper|swipeToDismiss|detectVerticalDrag' $PKG/ui/components/PhotoViewerActivity.kt | wc -l
   ```
   期望：`≥ 1`（当前 0）
3. **根布局宽高不被破坏**（仍是全屏容器）：
   ```bash
   rg -c 'match_parent' app/src/main/res/layout/activity_photo_viewer.xml
   ```
   期望：`≥ 2`
4. **不破功能 + 回归**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
