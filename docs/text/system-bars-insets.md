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

## 回归说明（2026-11-11，已在模拟器逐屏验证）

**验证方式**：构建 debug APK → 安装到 AVD(1080×2340, API34) → 逐屏截图 + uiautomator dump 核对。

**八屏全部验证（覆盖议题自列清单）**：

| 屏 | 结论 |
|---|---|
| 相册列表首页 | 顶栏 YuMoBox 未被状态栏遮挡；双 FAB 正常 |
| 相册详情 | 顶栏标题/返回在状态栏下；底部网格正常延伸 |
| 相册详情多选态 | 底栏 4 按钮在导航条上方、未被遮挡 |
| 设置页 | 顶栏"设置"在状态栏下，长列表正常滚动 |
| 关于页 | 顶栏"关于"在状态栏下，内容正常 |
| 标签抽屉 | 顶部"标签管理"在状态栏下；底部搜索框在导航条上方；阴影投影生效 |
| 标签选择全屏页 | 顶栏在状态栏下；**底部"移除/确定"栏在导航条上方**（nav inset 生效直接证据） |
| 全屏看图页 | 顶/底栏正常；放大 2.2x 时自动隐藏、缩回 1x 恢复 |

**结构断言（自动化）**：
- `enableEdgeToEdge` = 1
- BottomAppBar 缺 nav inset 的文件 = 0
- imeBottomDp = 0
- EdgeToEdgeLayoutSmokeTest 2 用例通过

**未覆盖**：横向（landscape）布局、超长列表滚到底部的极端情况。这两项需真机按需补测。
