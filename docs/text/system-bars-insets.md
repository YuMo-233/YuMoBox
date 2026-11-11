# 系统栏与边到边（insets）

> 关注点：状态栏、导航栏、键盘（IME）不被内容遮挡，也不重复留白；边到边显示统一。
> 优先级：P2　｜　依赖：tokens-spacing-radius　｜　触架构：否（但改动面广）

## 问题

全仓**没有统一 edge-to-edge 入口**：无 `enableEdgeToEdge`、无 `WindowCompat.setDecorFitsSystemWindows`（0 命中）。`targetSdk=36`（Android 15+ 强制边到边），但应用既未显式声明也未统一消费 insets。

Compose 侧 Insets 只有 4 处：
- `TagManagerDrawer.kt:164-166`：statusBarsPadding + navigationBarsPadding + imePadding
- `SelectionBottomBar.kt:60`：navigationBarsPadding
- `PhotoViewerActivity.kt`：手动 `WindowInsetsController`（View 侧）

**问题点**：
1. **嵌套 Scaffold 重复留白**：`MainActivity.kt:586` 外层 Scaffold + 各 Screen 内层 Scaffold（`AlbumsScreen:133` 等），内层只 `padding(innerPadding)` 未 `consumeWindowInsets` → 底部导航区重复留白。
2. **底部栏漏 nav inset**：`TagSelectionScreen.kt:418-419`、`TagSelectionGridScreen.kt:188-189` 的 BottomAppBar 硬编码 `height(72.dp)` 且无 `navigationBarsPadding` → 手势导航条下按钮被遮。
3. **IME 双重位移**：`TagManagerDrawer.kt:164` 已 `imePadding`，`:359` 又 `padding(bottom = imeBottomDp)`（自算键盘高度）→ 键盘弹起时双重上移。
4. `AlbumDetailScreen.kt:319` FAB 仅 `bottom=16dp`，无 nav inset。
5. `AboutScreen.kt:52` TopAppBar 放在 `verticalScroll` 内，inset 随滚动移走。

## 期望

1. **统一 edge-to-edge**：`MainActivity.onCreate` 调用 `enableEdgeToEdge()`，明确系统栏透明策略。
2. **根层消费 inset**：外层 Scaffold 用 `consumeWindowInsets(innerPadding)`，内层不再重复加。
3. **所有固定底部栏补 `navigationBarsPadding`**（含 FAB）。
4. **IME 只留一处**：保留 `imePadding`，删除自算 `imeBottomDp` 的第二套。

## 边界与确认项

- 边到边是全局改动，**必须逐屏回归**（尤其全屏看图的 View 侧 `PhotoViewerActivity`）。
- 不改各屏顶栏/底栏的实际高度，只修 inset 消费。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **已启用 edge-to-edge**：
   ```bash
   rg -c 'enableEdgeToEdge' $PKG | wc -l
   ```
   期望：`≥ 1`（当前 0）
2. **底部固定栏都补了 nav inset**（`BottomAppBar` 所在文件）：
   ```bash
   rg -l 'BottomAppBar' $PKG/ui | while IFS= read -r f; do rg -q 'navigationBarsPadding|contentWindowInsets' "$f" || echo "MISSING:$f"; done | wc -l
   ```
   期望：`= 0`（当前 **2** 个：`TagSelectionScreen.kt`、`TagSelectionGridScreen.kt`）
3. **IME 双套已去除**：
   ```bash
   rg -c 'imeBottomDp' $PKG/ui/drawer/TagManagerDrawer.kt
   ```
   期望：`= 0`（保留系统 imePadding 即可）
4. **不破功能 + 逐屏回归**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`

## 回归说明（2026-11-11）

**已做**：
- `EdgeToEdgeLayoutSmokeTest`：断言系统栏内边距存在时内容仍能正常测量且可见（不崩、不被挤出）。
  覆盖 statusBarsPadding + navigationBarsPadding 同时作用的场景。
- 结构断言：`enableEdgeToEdge` 命中 1；BottomAppBar 缺 inset 文件 = 0；imeBottomDp = 0。

**未做（如实说明，能力边界）**：
- **真机/模拟器逐屏目视回归**。无头环境无法看到实际留白效果；
  Roborazzi 目前只有 2 个对话框基线，未覆盖各屏全貌。
- 议题边界要求「尤其 View 侧 PhotoViewerActivity」。该页是沉浸式全屏（主动 hide 系统栏），
  与 edge-to-edge 的常规消费逻辑不同，需在真机上单独确认状态栏/导航栏显隐切换。

**建议**：合入真机前，人工过一遍以下屏的顶/底留白：相册列表、相册详情、设置、关于、
标签抽屉、标签选择（全屏）、看图页。重点是底部按钮是否被手势导航条遮挡。
