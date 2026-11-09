# YuMoBox 界面入口地图与无人调试手册

> 目标：让 AI / 自动化在没有人类协助的情况下，**从冷启动走到任意界面**，并知道**靠什么语义节点定位**。
>
> 基线：`debug` 包 ｜ 版本 0.6.4 (versionCode 44) ｜ AVD 镜像 Android 14 (API 34, `sdk_gphone64_x86_64`) ｜ 探索日期 2026-11-09
> 证据：`docs/debug_shots/NN_*.png`（32 张实机截图）

---

## 0. 先读这一段（决定你怎么做自动化）

| 事实 | 后果 |
|---|---|
| **纯 Compose，单 Activity + 自研状态机**。无 Navigation-Compose / NavGraph / Fragment / 底部 Tab / 业务 deep link | 没有「路由字符串」可跳。跳屏只能**点 UI**，或对 3 个 XML Activity 用 `am start` |
| **全仓 0 处 `testTag`，0 处 `testTagsAsResourceId`** | 不能用 `By.res` / testTag 定位 Compose 节点 |
| Compose 的 accessibility 语义**会**进 `uiautomator dump`，表现为 `text` / `content-desc`（`resource-id` 恒为空） | 定位策略：**优先 content-desc，其次唯一中文文本**，取 `bounds` 中心点点击 |
| 只有 PhotoViewer / WatermarkPreview / ImagePicker 三个 XML Activity 有真正的 `R.id.*` | 那几屏可以用 resource-id 定位 |
| **无登录门禁、无 onboarding、无 splash**。MSAL 只在设置页里做 OneDrive 同步 | 绝大多数界面「无需登录态」 |
| `PermissionsManager.needsManageAllFilesPermission()` 在 API≥30 时，只要没有 `MANAGE_EXTERNAL_STORAGE` 就返回 true；MainActivity 每次 RESUMED 都弹 Toast + 跳系统设置页 | **必须先用 appops 静默授权**，否则自动化每轮都被系统设置页劫持 |
| **appops 授权不跨模拟器重启持久** | 每次模拟器重启后重跑授权（见 §3） |
| 包名 debug 带 `.debug` 后缀，但 Activity 的 canonical name **不带** | `am start -n <pkg>/com.example.yumoflatimagemanager.MainActivity`（写 `.MainActivity` 会 `Error type 3`） |

---

## 1. 界面清单

> `验证`列：✅=本轮实机截图验证 ｜ 📄=源码推导（未实机验证）
> 类文件行号为源码定义处（非调用处）。

### 1.1 Activity（可被系统直接拉起）

| # | 名称 | 类文件 | 启动方式 | 验证 |
|---|---|---|---|---|
| 1 | 主界面宿主 MainActivity | `MainActivity.kt:133` | LAUNCHER；`am start -n <pkg>/com.example.yumoflatimagemanager.MainActivity` | ✅ 01 |
| 2 | 大图/视频查看器 PhotoViewerActivity | `ui/components/PhotoViewerActivity.kt:102` | `startActivity`（`PhotoViewerActivity.start()`，exported=false，**不能用 adb 拉起**） | ✅ 10/11 |
| 3 | 水印位置调整 WatermarkPreviewActivity | `ui/components/WatermarkPreviewActivity.kt:29` | `startActivity`（`WatermarkPreviewActivity.start()`，exported=false） | ✅ 15 |
| 4 | 图片选择器 ImagePickerActivity | `ui/components/ImagePickerActivity.kt:32` | `startActivity`（`ImagePickerActivity.start()`，exported=false）；入口：详情多选→「更多」→「添加水印」→「创建新预设」→ 类型「图片」→ 文本「选择水印图片」 | ✅ 44 |
| 5 | IdentityProbeActivity（仅 debug，无 UI） | `src/debug/.../debug/IdentityProbeActivity.kt:35` | `am start -n <pkg>/com.example.yumoflatimagemanager.debug.IdentityProbeActivity --es dir /sdcard/...`（exported=true） | 📄 |

### 1.2 Compose 一级屏（Screen 状态机 5 个）

| # | 名称 | 类文件 | 启动方式 | 验证 |
|---|---|---|---|---|
| 6 | Albums 相册列表（首页） | `ui/screens/AlbumsScreen.kt:42` | 默认屏 `Screen.Albums`；任意返回最终回此 | ✅ 01 |
| 7 | AlbumDetail 相册详情 | `ui/screens/AlbumDetailScreen.kt:54` | 点相册卡片 → `navigateToAlbumDetail()`；分类相册未配置时改跳 AlbumEdit | ✅ 07/08/09 |
| 8 | Settings 设置 | `ui/screens/SettingsScreen.kt:62` | 顶栏「更多」→「设置」→ `navigateToSettings()` | ✅ 17/18 |
| 9 | About 关于 | `ui/screens/AboutScreen.kt:29` | 顶栏「更多」→「关于」→ `navigateToAbout()` | ✅ 19 |
| 10 | AlbumEdit 分类相册编辑 | `ui/screens/AlbumEditScreen.kt:37` | 点「分类相册」或 多选分类相册→「编辑相册」 | ✅ 20/21 |

> 状态机定义：`ui/screens/Screen.kt:6`、`ui/ScreenManager.kt:37`。返回规则见 `MainActivity.kt:311`。

### 1.3 全屏覆盖层（MainActivity 外层 Box 叠加，zIndex 递增）

| # | 名称 | 类文件 | 启动方式 | 验证 |
|---|---|---|---|---|
| 11 | 标签管理抽屉（左 320dp 滑出） | `ui/drawer/TagManagerDrawer.kt:105` | 左下 FAB（desc「标签抽屉」/「标签管理」）→ `drawerController.openTagManager()` | ✅ 22 |
| 12 | SubTagAlbumScreen 子标签相册 | `ui/screens/SubTagAlbumScreen.kt:63` | 抽屉内标签项 desc「子标签相册」→ `openSubTagAlbum()`（zIndex 200） | ✅ 24 |
| 13 | TagVirtualAlbumScreen 标签虚拟相册 | `ui/screens/TagVirtualAlbumScreen.kt:61` | 子标签卡片点击（zIndex 250）；或 选择标签→desc「进入虚拟相册」（只读） | ✅ 25 |
| 14 | AlbumSelectionScreen 选择目标相册 | `ui/screens/AlbumSelectionScreen.kt:42` | 详情多选→「添加到」→ `showAlbumSelection()`（zIndex 300） | ✅ 26 |
| 15 | TagSelectionScreen 选择标签 | `ui/screens/TagSelectionScreen.kt:51` | 详情多选→「编辑标签」→ `showTagSelectionDialog()`（zIndex 300） | ✅ 28 |
| 16 | TagSelectionGridScreen 子标签网格选择 | `ui/screens/TagSelectionGridScreen.kt:52` | 选择标签页 desc「子标签网格选择」（zIndex 30，内嵌） | ✅ 29 |

### 1.4 顶栏菜单 / 多选态（非独立屏，但状态清晰可断言）

| # | 名称 | 实现位置 | 启动方式 | 验证 |
|---|---|---|---|---|
| 17 | 排序菜单（首页/详情两变体） | `ui/components/AppBarMenuHelper.kt:60` / `AlbumsTopAppBar.kt:99` | 顶栏 desc「排序」 | ✅ 02 |
| 18 | 更多菜单（网格列数/安全模式/刷新/设置/关于） | `ui/components/AppBarMenuHelper.kt:312` | 顶栏 desc「更多」 | ✅ 03 |
| 19 | 相册列表多选态（顶栏+底栏） | `ui/components/AlbumScreens` / `SelectionBottomBar.kt:37` | 顶栏 desc「选择」 | ✅ 06 |
| 20 | 详情多选底栏 + 二级操作栏 | `SelectionBottomBar.kt:37` / `SelectionSecondaryBottomBar.kt:27` | 详情顶栏 desc「选择」→点图→底栏「更多」 | ✅ 08/09 |
| 21 | PhotoViewer 图片信息面板 | `PhotoViewerActivity.kt` + `res/layout/info_panel_layout.xml` | PhotoViewer 内 desc「图片信息」 | ✅ 11 |

### 1.5 对话框（Compose Dialog / AlertDialog）

| # | 名称 | 类文件 | 启动方式 | 验证 |
|---|---|---|---|---|
| 22 | 创建新文件夹 | `ui/components/CreateAlbumDialog.kt:16` | 首页 FAB desc「添加」或卡片 desc「创建新相册」 | ✅ 30 |
| 23 | 重命名相册 | `ui/components/RenameAlbumDialog.kt:16` | 列表多选→「重命名」 | ✅ 31 |
| 24 | 确认删除 | `ui/components/DeleteConfirmDialog.kt:19` | 详情多选→「删除」 | ✅ 32 |
| 25 | 确认添加私有相册 | `ui/components/PrivateAlbumConfirmDialog.kt:27` | 列表多选→「设为私密」（**相册必须含子文件夹**，否则静默切换不弹框） | ✅ 33 |
| 26 | 选择操作（移动/复制） | `ui/components/MoveCopyDialog.kt:29` | AlbumSelectionScreen 选相册后 | ✅ 27 |
| 27 | 处理中进度 | `ui/components/OperationProgressDialog.kt:22` | 批量水印（≥50 张才来得及截到）；不可点外关闭 | ✅ 37 |
| 28 | 调整网格列数（Picker 版） | `ui/components/GridColumnSizeDialog.kt:26` | 相册列表「更多」→「网格列数」 | ✅ 04 |
| 29 | 调整网格列数（Slider 版，主/详情通用） | `ui/components/AppBarMenuHelper.kt:417` | 相册详情「更多」→「网格列数」 | ✅ 34 |
| 30 | 安全模式说明 | `ui/components/AppBarMenuHelper.kt:479` | 「更多」→ desc「安全模式说明」 | ✅ 05 |
| 31 | 重命名标签 | `ui/components/TagDialogs.kt:19` | 抽屉标签项 desc「重命名」 | ✅ 38 |
| 32 | 删除标签 | `ui/components/TagDialogs.kt:103` | 抽屉标签项**左滑→直接删除+撤销 Snackbar**（注意：不走确认框） | ✅ 41 |
| 33 | 添加引用（选择要引用的标签） | `ui/drawer/components/AddTagReferenceDialog.kt:31` | 标签项 desc「添加引用」 | ✅ 40 |
| 34 | 引用标签排序 | `ui/dialog/ReferenceTagSortDialog.kt:35` | **死代码**：`showReferenceTagSortDialogForParent` 无 UI 调用点 | ❌ 不可达 |
| 35 | 重置标签状态 | `TagManagerHeader.kt:39`（按钮）/ `TagDialogsContainer.kt:69` | 抽屉标题栏 desc「重置标签状态」→ **直接执行，不弹框** | ✅ 见 §5.3 |
| 36 | 新建标签组 | `ui/drawer/components/TagGroupNavigationBar.kt:273` | 抽屉「+」desc「新建标签组」 | ✅ 42 |
| 37 | 编辑标签组 | `TagGroupNavigationBar.kt:308` | **快速双击非默认标签组**（默认组不响应） | ✅ 45 |
| 38 | 标签组管理帮助 | `TagGroupNavigationBar.kt:484` | 「展开管理」→ desc「帮助」 | ✅ 43 |
| 39 | 创建标签教程 | `ui/drawer/TagManagerDrawer.kt:411` / `TagSelectionScreen.kt:466` | 搜索框为空时点 desc「创建标签」 | ✅ 23 |
| 40 | 放弃更改？ | `ui/screens/AlbumEditScreen.kt:150` | AlbumEdit 有改动时点返回 | ✅ 21 |
| 41 | 更新图片时间 | `ui/components/SelectionSecondaryBottomBar.kt:85` | 详情多选→「更多」→「设为当前时间」 | ✅ 35 |
| 42 | 选择水印预设 | `ui/components/WatermarkPresetDialog.kt:20` | 详情多选→「更多」→「添加水印」 | ✅ 12/14 |
| 43 | 创建/编辑水印预设 | `ui/components/WatermarkEditorDialog.kt:40` | 预设对话框「创建新预设」/「编辑」 | ✅ 13 |
| 44 | 选择保存方式 | `ui/components/WatermarkSaveOptionDialog.kt:13` | WatermarkPreviewActivity「应用到所有选中图片」 | ✅ 16 |
| 45 | 确认覆盖 | `ui/components/WatermarkSaveOptionDialog.kt:22` | 保存方式选「覆盖原图」→「下一步」 | ✅ 36 |
| 46 | 标签数据迁移（**未接线，当前不可达**） | `ui/components/TagMigrationStatusIndicator.kt:242` | 无调用点 | 📄 |

### 1.6 死代码界面（源码存在但本版本不可达，**不要浪费时间找**）

`MoveDialog.kt:26`、`TagSelectionDialog.kt:35`、`OperationResultDialog.kt:28`、`AllMediaScreen.kt:29`、`SlideSelectionDemo.kt:36`、`TagMigrationStatusIndicator`、**`ReferenceTagSortDialog`（`ui/dialog/ReferenceTagSortDialog.kt:35`）**。

> 最后一项本轮专门核实过：`TagViewModelNew.showReferenceTagSortDialogForParent()` 全仓**无任何 UI 调用点**，对话框虽已挂在 `TagDialogsContainer.kt:59`，但触发条件 `showReferenceTagSortDialog` 永远为 false → 实际不可达。

### 1.7 数据来源高亮（坑）

- 首页「主要相册」的三张卡 `所有 / 视频 / 分类相册` 是**虚拟相册**，不是真实文件夹。
- 「未分组 / 未分类」是标签抽屉里的系统分组。
- 所有 UI 文案**硬编码在 Kotlin 里**，只有指纹信息面板走 `res/values/strings.xml`；无多语言。

---

## 2. 入口路径（冷启动 → 目标界面，最短可复现）

通用前置：`判据` 列
- **登**：需要登录态 → 除水印/云同步外均为「否」
- **权**：`MANAGE_EXTERNAL_STORAGE` + `READ_MEDIA_IMAGES/VIDEO` → **全部需要**（见 §3）
- **拦**：是否有引导/弹窗拦截

起点统一为：`am start -n com.example.yumoflatimagemanager.debug/com.example.yumoflatimagemanager.MainActivity`（冷启动 5–9s）。

| 目标 | 最短路径 | 登 | 权 | 拦 |
|---|---|---|---|---|
| Albums 首页 | 冷启动即到 | 否 | 是 | 首次可能弹「管理所有文件」系统页 → 用 appops 预授权可跳过 |
| 排序菜单 | 首页 → 点 desc「排序」(≈871,224) | 否 | 是 | 无 |
| 更多菜单 | 首页 → 点 desc「更多」(≈1003,224) | 否 | 是 | 无 |
| 网格列数对话框 | 首页 →「更多」→ 文本「网格列数」 | 否 | 是 | 无 |
| 安全模式说明 | 首页 →「更多」→ desc「安全模式说明」 | 否 | 是 | 无 |
| 首页多选态 | 首页 → 点 desc「选择」(≈739,224) | 否 | 是 | 无 |
| 创建新文件夹 | 首页 → 点 FAB desc「添加」(≈959,2153) | 否 | 是 | 无（软键盘会遮挡，见 §5 输入坑） |
| 重命名相册 | 首页 →「选择」→ 点任一相册卡 → 底栏「重命名」 | 否 | 是 | 无 |
| **AlbumDetail** | 首页 → 点相册卡（y≈1291） | 否 | 是 | 分类相册若未配置会**改跳 AlbumEdit** |
| 详情多选底栏 | AlbumDetail → desc「选择」→ 点任一图片 | 否 | 是 | 无（图片需真实存在） |
| 详情二级操作栏 | 详情多选 → 底栏「更多」 | 否 | 是 | 无 |
| 确认删除 | 详情多选 → 「删除」→ 弹窗 | 否 | 是 | 无 |
| **PhotoViewerActivity** | AlbumDetail → **非多选态**点图片 | 否 | 是 | **首次弹系统「目前处于全屏模式」→ 必须点「知道了」** |
| 图片信息面板 | PhotoViewer → desc「图片信息」(≈992,224) | 否 | 是 | 无 |
| **选择水印预设** | AlbumDetail →「选择」→ 点图 →「更多」→「添加水印」 | 否 | 是 | 无 |
| 创建水印预设 | 选择水印预设 →「创建新预设」 | 否 | 是 | 预设名称为空时「保存」不可用 |
| **WatermarkPreviewActivity** | 创建水印预设 → 填名称 →「保存」→ 点新预设行 | 否 | 是 | 需选中 ≥1 张图 |
| 选择保存方式 | WatermarkPreviewActivity →「应用到所有选中图片」 | 否 | 是 | 无 |
| 图片选择器 ImagePicker | 水印预设/编辑器里「图片」类型 → desc「选择水印图片」 | 否 | 是 | 📄 未实机 |
| **Settings** | 首页 →「更多」→「设置」 | 否 | 是 | 无 |
| **About** | 首页 →「更多」→「关于」 | 否 | 是 | 无 |
| **AlbumEdit** | 首页 → 点「分类相册」卡（≈668,631） | 否 | 是 | 已有默认选择，直接点返回会弹「放弃更改」 |
| 放弃更改 | AlbumEdit 改选择 → desc「返回」 | 否 | 是 | 无 |
| **标签抽屉** | 首页 → 左下 FAB desc「标签抽屉」(≈121,2153) | 否 | 是 | 无 |
| 创建标签教程 | 抽屉搜索框为空 → desc「创建标签」 | 否 | 是 | 首次必弹；勾「不再显示此教程」后不再出现 |
| 重命名/删除/添加引用标签 | 抽屉内有标签项 → 对应 desc | 否 | 是 | 需先有标签 |
| 子标签相册 SubTagAlbum | 抽屉 → 标签项 desc「子标签相册」（**仅当该标签有引用/sub 标签**） | 否 | 是 | 无 |
| 标签虚拟相册 | SubTagAlbum → 点子标签卡 | 否 | 是 | 无 |
| TagSelectionScreen | 详情多选 →「编辑标签」 | 否 | 是 | 首次可能弹创建标签教程 |
| TagSelectionGridScreen | TagSelectionScreen → desc「子标签网格选择」 | 否 | 是 | 需该标签有子标签 |
| AlbumSelectionScreen | 详情多选 →「添加到」 | 否 | 是 | 无 |
| MoveCopyDialog | AlbumSelectionScreen → 点任一相册 | 否 | 是 | 无 |
| 新建/编辑标签组 | 抽屉 desc「新建标签组」/双击非默认组 | 否 | 是 | 📄 |
| 私有相册确认 | 列表多选 →「设为私密」（相册含子文件夹） | 否 | 是 | 📄 需构造子文件夹 |
| 更新图片时间 | 详情多选 →「更多」→「设为当前时间」 | 否 | 是 | 无 |
| 确认覆盖 | 水印预览 → 保存方式选「覆盖原图」→「下一步」 | 否 | 是 | **不可撤销**，自动化不要点最后一个「确认覆盖」 |
| 处理中进度 | 批量水印（≥50 张）时自动出现 | 否 | 是 | 不可点外/返回关闭 |
| 图片选择器 ImagePicker | 详情多选→「更多」→「添加水印」→「创建新预设」→「图片」→「选择水印图片」 | 否 | 是 | 无 |

**投屏式启动（不点 UI）的可用捷径**：只有 MainActivity 与 debug 的 IdentityProbeActivity 可以。其余 3 个 Activity `exported=false`，必须点 UI 进。

---

## 3. 模拟器前置条件

### 3.1 启动（**必须用快捷方式**）

```bat
:: REDACTED_SHORTCUT 展开后等价于：
"%LOCALAPPDATA%\Android\Sdk\emulator\emulator.exe" -avd YuMoBox -gpu swiftshader_indirect
```

> ⚠️ **不要省略 `-gpu swiftshader_indirect`**。本轮实测：用默认 GPU 模式启动的实例会自行退出（宿主 GPU 资源问题），表现为「设备掉线 → app 回到桌面 → 系统重启」，并让 appops 授权与 /sdcard 测试数据一起丢失。快捷方式里的软件渲染是稳定配置。

等待就绪：

```bash
adb wait-for-device
# 轮询到 1 为止（快照冷启动约 10–20s）
adb shell getprop sys.boot_completed
```

### 3.2 安装 APK

```bash
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
APK=app/build/outputs/apk/debug/app-debug.apk      # 现成产物，比 gradlew installDebug 快
$ADB install -r "$APK"
$ADB shell dumpsys package $PKG | grep -E "versionName|versionCode"
```

> Git Bash 必须 `export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'`，否则 `/sdcard/...` 会被路径转换改写。

### 3.3 必做授权（每次模拟器重启后都要重跑）

```bash
# MANAGE_EXTERNAL_STORAGE：不做这步，MainActivity 每次回前台都弹 Toast 并跳系统设置页
$ADB shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
# 运行时媒体权限
$ADB shell pm grant $PKG android.permission.READ_MEDIA_IMAGES
$ADB shell pm grant $PKG android.permission.READ_MEDIA_VIDEO
$ADB shell pm grant $PKG android.permission.READ_MEDIA_VISUAL_USER_SELECTED
# 校验（以 appops get 为准，系统设置页 UI 显示滞后）
$ADB shell appops get $PKG MANAGE_EXTERNAL_STORAGE   # 期望 allow
```

### 3.4 环境固化（保证截图与锚点可复现）

```bash
$ADB shell settings put system accelerometer_rotation 0   # 锁竖屏
$ADB shell settings put system user_rotation 0
$ADB shell cmd uimode night no                            # 浅色（深色会改配色，不影响锚点）
$ADB shell settings put global window_animation_scale 0   # 与 debug 版 0ms 动画叠加，确保无中间态
$ADB shell settings put global transition_animation_scale 0
$ADB shell settings put global animator_duration_scale 0
```

> 深色/横屏/折叠屏：本项目**没有**折叠屏适配分支；横竖屏会影响网格列数（对话框标题会写「（竖屏）/（横屏）」），锚点文本随之变化，探索时固定竖屏最省事。通知权限：应用不申请 POST_NOTIFICATIONS，无需处理。

### 3.5 造测试数据（相册为空时详情/大图/水印都进不去）

debug 包内置生成器（release 无）：

1. 冷启动 → 首页右侧偏上 FAB desc「生成测试相册」（≈959,1729，图形为「AI」）
2. 弹窗选档位：`50 张 / 200 张 / 500 张 / 1000 张`（本手册用 50）
3. 等待 8–12s → 首页出现 `DebugAlbum_50_<时间戳>`，相册数 +1，「所有」项目数 +N

> 原理：写入 `/sdcard/Pictures/<相册名>/` 并由 MediaStore 扫描，零数据模型改动。
> 清理：`$ADB shell rm -rf /sdcard/Pictures/DebugAlbum_*` 后重启 app 即可回落。

### 3.6 Mock 登录

**无**。MSAL 只在设置页用于 OneDrive 同步，不做门禁；不登录也能走遍除云同步外的全部界面。

---

## 4. 锚点元素表

> Compose 节点：`resource-id` 恒空；`content-desc` 优先，其次唯一文本。
> XML 节点：有真实 `resource-id`。
> 坐标仅供人工参考，**自动化请从 dump 里现取 bounds 中心点**（本次探索即如此）。

### 4.1 Albums 首页
- content-desc：`选择` `排序` `更多` `添加` `标签抽屉` `生成测试相册`(debug) `创建新相册`
- 唯一文本：`YuMoBox` `主要相册` `我的相册` `所有` `视频` `分类相册` `创建新相册`
- **状态观测（debug 专属）**：底部状态条 `相册 | 选中N | 相册M | <打开的覆盖层>` — 一眼读当前上下文

### 4.2 排序 / 更多菜单
- 排序：文本 `主要相册` `按名称排序` `按修改时间排序` `按图片数量排序` `排序方向` `我的相册`；desc `当前排序` `当前排序方向`
- 更多：文本 `网格列数` `安全模式` `刷新` `设置` `关于`；desc `安全模式说明`

### 4.3 对话框
| 对话框 | 锚点 |
|---|---|
| 调整网格列数（列表版） | 标题 `调整相册列表网格列数（竖屏）`；`当前选择: N 列`；`取消` `确定` |
| 调整网格列数（通用版） | 标题 `调整网格列数（横屏/竖屏）`；`当前选择: N 列` |
| 安全模式说明 | `说明` `我知道了` |
| 创建新文件夹 | `创建新文件夹` `请输入文件夹名称` `取消` `确定`（输入框是原生 EditText） |
| 重命名相册 | `重命名相册` `新名称` `取消` `重命名` |
| 确认删除 | `确认删除` `取消` `删除`（正文含「确定要删除选中的 N 个文件吗？」） |
| 选择操作 | `选择操作` `将 N 个项目添加到「X」` `移动` `复制` `取消` |
| 选择水印预设 | `选择水印预设` `取消` `导入` `创建新预设`；预设行=名称+`文字: © 2025`；desc `分享水印包` `编辑` `删除` |
| 创建/编辑水印预设 | `创建水印预设`/`编辑水印预设` `预设名称` `水印类型` `文字` `图片` `水印文字` `加粗` `初始位置（锚点）` 九宫格 `左上…右下` `效果预览（示意底图）` `取消` `保存`；desc `水印效果预览` |
| 选择保存方式 | `选择保存方式` `将为 N 张图片添加水印` `创建新文件` `覆盖原图` `取消` `下一步` |
| 放弃更改 | `放弃更改？` `已修改的选项将被丢弃。` `继续编辑` `放弃` |
| 创建标签教程 | `创建标签教程` `请在搜索框中输入标签名称，然后点击加号按钮创建标签` `不再显示此教程` `我知道了` |

### 4.4 多选态
- 顶栏：`取消` `全选`；文本 `已选择 N 项`
- 列表底栏：`删除` `重命名` `设为私密` `取消私密` `编辑相册` `更多`（desc = 文本）
- 详情底栏：`分享` `添加到` `删除` `编辑标签` `更多`
- 详情二级栏：`添加水印` `临时展示` `设为当前时间`

### 4.5 AlbumDetail
- content-desc：`返回` `选择` `排序` `更多` `标签管理` `快滚胶囊`(debug常驻) `预览` `已选择`
- 状态条：`相册详情 | 选中N`
- 空态：`这里空荡荡的`；过滤空：`标签过滤没有显示内容` + `点击清除标签`

### 4.6 PhotoViewerActivity（XML，有 resource-id）
- desc：`图片信息`
- resource-id：`pager` `image_counter`（文本 `1/50`）`btn_info` `info_overlay` `info_panel_container` `info_panel`
- 信息面板内 id：`row_name/value_name` `row_time/value_time` `row_size/value_size` `row_path/value_path` `histogram_title`（`等效35mm胶片焦距`）等
- 视频页：`player_view` `fullscreen_button`（desc `切换全屏`）`cancel_indicator`
- debug 缩放替身：右侧面板文本 `＋` `－` `1.0×…`（**仅 debug，会污染截图**）

### 4.7 WatermarkPreviewActivity（XML）
- 文本：`调整水印位置` `同步` `1/N` `应用到所有选中图片`
- resource-id：`photo_view` `watermark_overlay` `sync_button` `prev_button` `image_counter` `next_button` `close_button` `confirm_button`

### 4.8 Settings
- desc：`返回` `当前主题` `用户头像` `展开` `收起`
- 文本分区：`连接到Microsoft` `使用微软账户登录` `设置云端镜像` `自动同步` `上传设置到云端` `外观主题` `随机排序` `像素画兼容` `像素画判断阈值` `标签回收站` `图片哈希失效时间`
- 主题名：`薰衣草梦` `薄荷奶糖` `蜜桃乌龙` `海盐焦糖` `奶油香草`
- 失效时间 chips：`立即` `1天` `3天` `7天` `30天`（debug 另有 `1分/5分/10分/30分`）

### 4.9 About
- desc：`返回`；文本：`关于` `YuMoBox` `轻量本地图片管理` `最后更新：` `作者与项目` `简介` `隐私与数据` `声明` `鸣谢` `Bilibili` `Gitee 仓库` `LICENSE`

### 4.10 AlbumEdit
- desc：`返回` `已选中`；文本：`编辑分类相册` `保存` `没有可选择的相册`；卡片文本 `所有` `视频` `N 张`

### 4.11 标签抽屉
- 顶部：`标签管理`；desc `重置标签状态`（**注意：它不是关闭按钮**）
- 分组：`未分组` `未分类` `暂无标签`
- 搜索：`搜索标签…`；desc `清除搜索` `创建标签`
- 组管理：`新建标签组` `展开管理` `标签组管理` `帮助` `完成`
- 标签项：文本=标签名；desc `子标签相册`(仅有子标签时出现) `展开`/`折叠` `重命名` `添加引用` `已激活`/`已排除` `移除引用` `拖拽排序`；左滑desc `删除`
- 关闭抽屉：点右侧遮罩（≈980,1200），**不要点右上角的「重置标签状态」**

### 4.12 覆盖层
| 界面 | 锚点 |
|---|---|
| SubTagAlbumScreen | desc `关闭` `排序` `查看子标签`；文本=标签名、`(N)`、`暂无子标签`、`N 个项目` |
| TagVirtualAlbumScreen | desc `返回` `选择` `排序` `更多` `安全模式说明` `标签抽屉`；文本=标签名、`暂无图片` |
| AlbumSelectionScreen | desc `返回`；文本 `选择目标相册` `没有可选择的相册` `N 个项目` |
| TagSelectionScreen | desc `关闭` `清除搜索` `创建标签` `子标签网格选择` `展开`；文本 `选择标签` `搜索标签…` `有引用标签的本体标签` `无引用标签的本体标签` `移除` `取消` `确定` |
| TagSelectionGridScreen | desc `返回标签列表` `已选中` `进入虚拟相册`；文本=父标签名、`暂无子标签` `移除` `取消` `确定` |

---

## 5. 无人调试 SOP

### 5.1 观察-操作-再观察闭环（**不可跳步**）

```
snapshot → 选一个带 content-desc 的节点 → 取 bounds 中心点 → tap
        → 重新 dump → 断言：预期的唯一文本/desc 出现了（或消失了）
        → 成功才进下一步；失败先看 logcat
```

硬规则：
1. **每次 tap 后必须重新 dump**。Compose 动画虽被压到 0ms，但异步加载（相册扫描、水印生成）仍会短暂延迟，建议 tap 后 `sleep 1~3`。
2. **点击目标必须是 dump 里的节点中心点**，不要用截图目测坐标（Read 显示的是缩略图，比例不是 1:1）。
3. 文本匹配用**精确相等**，不要用子串（`排序` 既是按钮 desc 又是菜单标题；`更多` 在顶栏和底栏都有）。取 dump 时同时看 `bounds` 区分区域。
4. 断言「页面真的变了」= 上一屏的**唯一锚点消失** 且 新屏的**唯一锚点出现**。

### 5.2 卡住判定（命中任一 → 暂停并报告，不要硬试）

1. **连续 2 次 dump 完全一致**（排除时间/坐标文本后），且点击无效果。
2. 出现 **ANR / Crash**：
   ```bash
   adb logcat -d | grep -E "FATAL EXCEPTION|ANR in|Force finishing"
   ```
3. **被弹回登录页 / 系统设置页 / 桌面**（说明权限或环境被重置，回到 §3.3 重授权）。
4. 当前 Activity 已不是目标（用 `dumpsys window | grep mCurrentFocus` 核对）。

### 5.3 黑名单动作（绝对不要点）

- 任何 **删除** 确认按钮：`确认删除`→`删除`、`删除标签`→`删除`、`清空全部`
- `确认覆盖`（不可撤销地改原图）
- 系统权限弹窗的「允许」、账号登录/注销/支付
- 抽屉右上角 desc `重置标签状态`（**直接执行、不弹确认框**，会立刻清空筛选与展开态；它不是关闭按钮）
- 没有 content-desc 又不是唯一文本的图标（宁可换路径，不要猜坐标）

### 5.4 MCP 语义工具 → adb 等价命令

> 本会话没有加载 mobile-mcp（`.trae` 下无 `mcp.json`；`adb devices` 为空）。下表把文档里用到的「语义动作」映射成可直接执行的 adb，两者可互换。

| MCP 语义动作 | adb 等价命令 |
|---|---|
| `screenshot` | `adb exec-out screencap -p > shot.png`（**不要用 PowerShell `>` 重定向，会损坏 PNG**） |
| `describe_ui` / `dump_ui` | `adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml` |
| `get_app_state` | `adb shell dumpsys window \| grep mCurrentFocus`（前台 Activity）+ `adb shell dumpsys activity activities \| grep -m1 mResumedActivity` |
| `logcat` | `adb logcat -d -t 200`；崩溃过滤 `\| grep -E "FATAL\|ANR in"` |
| `list_elements_on_screen` | 解析上条 dump：取 `text=` / `content-desc=` / `bounds=` 三元组 |
| `click_on_screen_at_coordinates` | `adb shell input tap X Y`（X,Y = bounds 中心点） |
| `swipe_on_screen` | `adb shell input swipe X1 Y1 X2 Y2 300` |
| `launch_app` | `adb shell am start -W -n $PKG/com.example.yumoflatimagemanager.MainActivity` |
| `terminate_app` | `adb shell am force-stop $PKG` |
| `press_key` | `adb shell input keyevent <KEYCODE>`（BACK=4, ENTER=66, HOME=3） |
| `type_text` | `adb shell input text "abc"`（**中文输入有坑，见 §5.5**） |

### 5.5 输入类界面的坑（实测踩过）

- **拼音劫持**：`adb shell input text "demodir"` 会进 Gboard 拼音组合区，未曾提交时 `EditText` 的 `text` 仍为空，直接点「确定」= 空名 → 创建失败（本轮实测：相册名变成 `n` 或空，`/sdcard/Pictures/demodir` 未生成）。
  - **可靠做法**：`input text` 之后 **`input keyevent 66`（回车）提交组合文本**，再点「确定」。
  - 备选：长按**空格键**→「更改键盘」→ 选 Alphabet/QWERTY。
  - 或者用 ASCII 且**不创建依赖命名的数据**（水印预设名 `wmtestd` 即这么拿到）。
- **软键盘遮挡**：对话框底部的「确定/保存」会被键盘顶上去。输入完先 `input keyevent 4` 收键盘，再 dump 取按钮坐标。
- **`uiautomator dump` 可能 stale**：连续三次字节级一致要怀疑，用 `exec-out screencap` 看真实画面裁决。

### 5.6 debug 版专属的观测红利（善用）

| 设施 | 路径 | 用法 |
|---|---|---|
| 底部状态条 | 常驻 | 直接读 `页面 \| 选中N \| 相册M \| 覆盖层` 判断当前上下文 |
| 触摸坐标红圈 | 点击后 | 截图核对落点是否命中（红圈+坐标文本） |
| 快滚胶囊 | 详情页右侧 | desc `快滚胶囊`，拖它滚动长列表 |
| 测试相册生成器 | 首页 FAB `AI` | 一键造数据（见 §3.5） |
| Snackbar 常驻 | 删除/标签操作后 | debug 下不自动消失，方便读文案 |
| 动画 0ms | 全局 | 截图总是最终态 |

---

## 6. 验证证据

> 所有截图来自本次实机探索，设备 1080×2340，竖屏，浅色，debug 0.6.4。

| 界面 | 截图 | 该图关键节点（用于断言） |
|---|---|---|
| Albums 首页 | `docs/debug_shots/01_albums_home.png` | `YuMoBox`、`主要相册`、`我的相册`、状态条 `相册 \| 选中0 \| 相册4` |
| 排序菜单 | `02_albums_sort_menu.png` | `按修改时间排序`、`排序方向` |
| 更多菜单 | `03_albums_more_menu.png` | `网格列数` `安全模式` `刷新` `设置` `关于` |
| 网格列数（列表版） | `04_grid_column_dialog.png` | `调整相册列表网格列数（竖屏）`、`当前选择: 4 列` |
| 安全模式说明 | `05_safe_mode_help.png` | `说明`、`我知道了` |
| 首页多选态 | `06_albums_selection_mode.png` | `已选择 0 项`、`全选`、底栏 `删除/重命名/设为私密/更多` |
| AlbumDetail | `07_album_detail.png` | desc `标签管理`、状态条 `相册详情 \| 选中0`、`快滚胶囊` |
| 详情多选底栏 | `08_album_detail_selection.png` | `已选择 0 项`、`分享/添加到/删除/编辑标签/更多` |
| 详情二级操作栏 | `09_album_detail_secondary_bar.png` | `添加水印` `临时展示` `设为当前时间`、`已选择 1 项` |
| PhotoViewerActivity | `10_photo_viewer.png` | `1/50`、desc `图片信息`、debug 缩放面板 |
| 图片信息面板 | `11_photo_viewer_info_panel.png` | `名称` `时间` `大小` `路径`、`等效35mm胶片焦距` |
| 选择水印预设 | `12_watermark_preset_dialog.png` | `选择水印预设`、`创建新预设` |
| 创建水印预设 | `13_watermark_editor_dialog.png` | `预设名称` `水印类型` `九宫格锚点` `保存` |
| 预设已创建态 | `14_watermark_preset_created.png` | 预设名 `wmtestd`、`文字: © 2025`、desc `编辑/删除` |
| WatermarkPreviewActivity | `15_watermark_preview.png` | `调整水印位置`、`同步`、`应用到所有选中图片` |
| 选择保存方式 | `16_watermark_save_option.png` | `选择保存方式`、`创建新文件` `覆盖原图` |
| Settings | `17_settings.png` | `连接到Microsoft` `设置云端镜像` `外观主题` |
| Settings 下半 | `18_settings_scrolled_lower.png` | `像素画判断阈值` `图片哈希失效时间` `立即/1天/3天/7天/30天` |
| About | `19_about.png` | `轻量本地图片管理`、`作者与项目`、`BiliBili`/`Gitee 仓库` |
| AlbumEdit | `20_album_edit.png` | `编辑分类相册`、`保存`、`N 张` |
| 放弃更改 | `21_album_edit_discard_dialog.png` | `放弃更改？`、`继续编辑` `放弃` |
| 标签抽屉 | `22_tag_drawer.png` | `标签管理`、`未分组`、`搜索标签…` |
| 创建标签教程 | `23_tag_create_tutorial.png` | `创建标签教程`、`不再显示此教程` |
| 子标签相册 | `24_subtag_album.png` | 标题 `taga`、卡片 `childA` + `0 个项目`、desc `关闭` `排序` `标签抽屉`；状态条 `… \| 标签抽屉+子标签` |
| 标签虚拟相册 | `25_tag_virtual_album.png` | 标题 `childA`、`暂无图片`、desc `返回/选择/排序/更多`；状态条回到 `相册 \| 选中0` |
| 选择目标相册 | `26_album_selection_screen.png` | `选择目标相册`、`50 个项目` |
| 选择操作 | `27_move_copy_dialog.png` | `选择操作`、`移动` `复制` |
| 选择标签 | `28_tag_selection_screen.png` | `选择标签`、`有引用标签的本体标签`、`移除/取消/确定` |
| 子标签网格选择 | `29_tag_selection_grid.png` | desc `返回标签列表` `进入虚拟相册`、`childA` |
| 创建新文件夹 | `30_create_album_dialog.png` | `创建新文件夹`、`请输入文件夹名称` |
| 重命名相册 | `31_rename_album_dialog.png` | `重命名相册`、`新名称` |
| 确认删除 | `32_delete_confirm_dialog.png` | `确认删除`、`取消` `删除` |
| 确认添加私有相册 | `33_private_album_confirm.png` | `确认添加私有相册`、`subfolderA`、`是否继续？`、`确认` `取消` |
| 网格列数（详情/Slider 版） | `34_grid_column_detail.png` | `调整网格列数（竖屏）`、`当前选择: 4 列` |
| 更新图片时间 | `35_update_image_time.png` | `更新图片时间`、`将选中 1 张图片的修改时间…`、`确定` `取消` |
| 确认覆盖 | `36_confirm_overwrite.png` | `确认覆盖`、`此操作不可撤销！` |
| 处理中进度 | `37_operation_progress.png` | `处理中…`、`36 / 51`、`取消` |
| 重命名标签 | `38_rename_tag_dialog.png` | `重命名标签`、`parentTag`、`确定` `取消` |
| 水印完成态 | `39_watermark_done_snackbar.png` | Snackbar `成功创建 N 张带水印的新图片` |
| 添加引用 | `40_add_tag_reference_dialog.png` | `选择要引用的标签`、`soloTag`、`取消` |
| 删除标签（非对话框） | `41_delete_tag_undo_snackbar.png` | Snackbar `已删除 soloTag` + `撤回`（左滑即删，**无确认框**） |
| 新建标签组 | `42_new_tag_group_dialog.png` | `新建标签组`、`标签组名称`、`创建` `取消` |
| 标签组管理帮助 | `43_tag_group_help.png` | `标签组管理`、`筛选标签` `管理标签组` `编辑标签组`、`知道了` |
| ImagePickerActivity | `44_image_picker.png` | `主要相册` `我的相册`、`所有`、`102 个项目` |
| 编辑标签组 | `45_edit_tag_group_dialog.png` | `编辑标签组`、`标签组名称` `标签选择` `搜索标签`、`删除标签组` `取消` `确定` |

**统计**：45 张截图覆盖 **43 个界面单元**（`12`/`14` 同属「选择水印预设」的两个状态；`17`/`18` 同属「设置」上下半屏；`37`/`39` 是同一水印任务的进行态与完成态；`32` 是相册、`41` 是标签的删除确认——后者是 Snackbar 不是对话框）。
全表共登记 **45 个可达界面单元 + 1 个未接线**，其中 **43 个实机验证（✅）**、1 个仅源码推导（IdentityProbeActivity）、1 个确认不可达（引用标签排序，死代码）。

---

## 附录 A · 证据基线

| 项 | 值 |
|---|---|
| APK | `app/build/outputs/apk/debug/app-debug.apk` |
| versionCode / versionName | 44 / 0.6.4 |
| applicationId | `com.example.yumoflatimagemanager.debug`（release 无后缀） |
| namespace | `com.example.yumoflatimagemanager` |
| compileSdk / minSdk / targetSdk | 36 / 26 / 36 |
| AVD | `YuMoBox`，`system-images/android-34/google_apis/x86_64`，1080×2340 @440dpi |
| 探索日期 | 2026-11-09 |
| 数据 | 1 个测试相册 `DebugAlbum_50_<ts>`，50 张；2 个标签 `taga`(根)+`childA`(引用) |
| 手工注入的数据 | `/sdcard/YuMoBox/tags/tag_2.json`（子标签）+ 改写 `tag_1.json` 的 `referencedTags`（仅为触发「子标签相册」入口，UGC 数据，非代码改动） |

## 附录 B · 冷启动冒烟脚本（可直接跑）

```bash
#!/usr/bin/env bash
set -u
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
ACT=com.example.yumoflatimagemanager.MainActivity

$ADB wait-for-device
for i in $(seq 1 30); do
  [ "$($ADB shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
  sleep 5
done

$ADB install -r app/build/outputs/apk/debug/app-debug.apk
$ADB shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do
  $ADB shell pm grant $PKG android.permission.$p
done
$ADB shell settings put system accelerometer_rotation 0
$ADB shell settings put system user_rotation 0
$ADB shell cmd uimode night no

$ADB shell am force-stop $PKG
$ADB shell am start -W -n $PKG/$ACT
sleep 6

$ADB shell uiautomator dump /sdcard/ui.xml >/dev/null
$ADB shell cat /sdcard/ui.xml | grep -o 'YuMoBox' | head -1 \
  && echo "✅ 首页已就绪" || echo "❌ 未到首页，检查权限/崩溃日志"
```

## 附录 C · 本轮踩到的坑（复现式提醒）

1. **`am start -n <pkg>/.MainActivity` 报 Error type 3** —— 必须写全类名 `com.example.yumoflatimagemanager.MainActivity`（pkg 有 `.debug` 后缀，类名没有）。
2. **默认 GPU 模式模拟器会自行退出** —— 用快捷方式里的 `-gpu swiftshader_indirect`。
3. **模拟器重启清空 appops 与 /sdcard** —— 重启后必须重跑 §3.3 + §3.5。
4. **首次进 PhotoViewer 弹系统全屏提示** —— 点 `知道了`（≈849,702），否则挡住「图片信息」按钮。
5. **`input text` 被拼音组合区吞掉** —— 必须补 `keyevent 66` 回车。
6. **标签抽屉右上角 ✕ 是「重置标签状态」不是关闭** —— 关抽屉点右侧遮罩（≈980,1200）。
7. **「子标签相册」按钮需要该标签有引用/子标签才出现** —— 空标签看不到这个入口。
8. **「分类相册」为空时点击会进专辑编辑页** —— 这是 `SelectionActionsImpl` 的预期行为，别误判为 bug。
9. **创建标签教程首次必弹** —— 勾 `不再显示此教程` 后才不再拦。
10. **标签左滑删除没有确认框** —— 滑完立刻删，只给一个 `已删除 X` + `撤回` 的 Snackbar（debug 下常驻）。自动化误滑 = 直接丢数据，务必先确认目标行的 bounds。
11. **「设为私密」只有相册含子文件夹才弹确认框** —— 不含子文件夹时静默切换，`PrivateAlbumConfirmDialog` 不会出现。
12. **默认标签组（未分组）双击无反应** —— 编辑标签组只对自建组生效；且两次点击必须在同一 shell 内连发（`adb shell "input tap X Y; input tap X Y"`），分开执行间隔太长识别不成双击。

## 附录 D · 反向抽查（文档写完后的回放验证）

清空测试数据后，按 §2 的步骤从冷启动重走，确认文档可复现（2026-11-09）：

| 抽查路径 | 命令序列 | 结果 |
|---|---|---|
| 冷启动 → Settings | `force-stop` → `am start` → tap desc`更多` → tap 文本`设置` | ✅ 出现 `设置云端镜像` / `上传设置到云端` / `外观主题` |
| Settings → About | tap desc`返回` → tap desc`更多` → tap 文本`关于` | ✅ 出现 `关于` / `轻量本地图片管理` / `作者与项目` |
| About → 标签抽屉 | tap desc`返回` → tap desc`标签抽屉` | ✅ 出现 `标签管理` / `暂无标签` / `搜索标签…` |

> 抽查在**数据清空后**（无相册、无标签）执行，说明 §2 中不依赖测试数据的路径确实可复现。
> 依赖数据的路径（详情/大图/水印/子标签相册/选择类覆盖层）需先跑 §3.5 造数据。

补充抽查（造数据后执行）：

| 抽查路径 | 命令序列 | 结果 |
|---|---|---|
| 详情 → 更新图片时间 | 相册卡 → desc`选择` → 点图 →「更多」→「设为当前时间」 | ✅ 出现 `更新图片时间` + `确定`/`取消` |
| 详情 → ImagePicker | 详情多选 →「更多」→「添加水印」→「创建新预设」→「图片」→「选择水印图片」 | ✅ `mCurrentFocus` 变为 `ImagePickerActivity`，出现 `主要相册`/`我的相册` |

## 附录 E · 探索过程中的 5 次判断修正（源码与实机不一致之处）

实机跑下来，有 5 处与最初「读源码推断」的结论不同，已全部按实机结果更正：

| # | 源码推断 | 实机事实 |
|---|---|---|
| 1 | 删除标签应弹「删除标签」确认框（`DeleteTagDialog`） | 抽屉里**左滑即删**，只给 `已删除 X` + `撤回` 的 Snackbar；`DeleteTagDialog` 在抽屉主路径上没有接 |
| 2 | 抽屉标题栏 ✕ = 重置，会弹「重置标签状态」确认框 | `TagManagerDrawer.kt:314` 的 `onResetClick` **直接执行**清理，不弹框；三处 AlertDialog 里只有部分路径接入 |
| 3 | 「设为私密」应弹 `PrivateAlbumConfirmDialog` | 仅当相册含**子文件夹**才弹；否则静默切换 |
| 4 | 「编辑标签组」双击任意组标签 | 默认组「未分组」`isDefault` 直接 return；且必须同 shell 连发两次 `input tap` 才够快 |
| 5 | `ReferenceTagSortDialog` 可从标签项进入 | 全仓无 UI 调用点，**实际不可达**（已移入 §1.6 死代码） |

> 这 5 条也是本手册最有价值的部分：它们只能靠实机点出来，读代码会被「组件已写好」误导。
