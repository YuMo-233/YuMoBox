## 背景

云相册大图查看器「低清 → 高清」后只剩左上角一块的排查（Item 353 续）。上一轮用 displayRect 的几何值排掉了「零尺寸先设图」时序；本轮补一条**渲染级**判据：不看矩阵数学值，直接看**画出来的像素**。

## 这条测试做什么

`ViewerCanvasSwapRenderTest`（Robolectric，`@GraphicsMode(NATIVE)` 真栅格化）：
- 把真 `PhotoView` 放进 1080x1920 宿主（真 measure/layout）；
- 四象限不同色位图（TL 红 / TR 绿 / BL 蓝 / BR 黄）；
- 走生产同一条链路：方形预览 400x400 → 高清 4:3 4000x3000；
- `photoView.draw(Canvas)` 真画到 1080x1920 的 Bitmap；
- 采样四象限中心 60x60 平均色，断言四个象限各是各的颜色（整张图真铺满）。

三个用例：
1. `生产链路_预览换高清后四象限完整` —— 生产路径（`startCanvasSwap` 同款 `setImageDrawable` + `setScale`）四象限完整。
2. `假设_intrinsic与基准矩阵错配仍铺满四象限` —— 故意把 intrinsic 与基准矩阵搞错配，当前 `drawBitmapLayer` 因把位图 scale 到 bounds，**仍铺满**，结构上不会只剩左上角。
3. `反证_原图1比1直画才出现左上角` —— 只有「原图 1:1 直画、不 scale 到 bounds」的旧写法才会只剩左上角，证明本判据抓得到左上角。

## 结论（CI 数值见评论）

待 CI 回填四象限采样数值。
