# 相册首页与相册详情 · 无人调试手册

> 模块范围：Albums 首页、AlbumDetail 相册详情、排序/更多顶栏菜单、首页与详情多选态、创建/重命名/删除相册对话框。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 实机核实 2026-11-09。
> 来源：融合 `docs/debug_map.md` §1/§2/§4/§5 与 `docs/testing_handbook.md` §2/§3，并按源码与实机 dump 校正。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单

| 界面 | 类文件 | 入口 | 验证 |
|---|---|---|---|
| Albums 相册列表（首页） | `ui/screens/AlbumsScreen.kt:42` | 冷启动默认屏 `Screen.Albums` | ✅ 实机 dump |
| AlbumDetail 相册详情 | `ui/screens/AlbumDetailScreen.kt:54` | 点相册卡 → `navigateToAlbumDetail()` | ✅ 源码 |
| 排序菜单 | `ui/components/AppBarMenuHelper.kt:60` / `AlbumsTopAppBar.kt:99` | 顶栏 desc「排序」 | ✅ 源码 |
| 更多菜单 | `ui/components/AppBarMenuHelper.kt:312` | 顶栏 desc「更多」 | ✅ 实机 dump |
| 首页多选态 | `SelectionBottomBar.kt:37` | 顶栏 desc「选择」 | ✅ 源码 |
| 详情多选底栏 + 二级操作栏 | `SelectionBottomBar.kt:37` / `SelectionSecondaryBottomBar.kt:27` | 详情「选择」→ 点图 → 底栏「更多」 | ✅ 源码 |
| 创建新文件夹 | `ui/components/CreateAlbumDialog.kt:16` | 首页 FAB desc「添加」/ 卡片 desc「创建新相册」 | ✅ 源码 |
| 重命名相册 | `ui/components/RenameAlbumDialog.kt:16` | 列表多选 →「重命名」 | ✅ 源码 |
| 确认删除 | `ui/components/DeleteConfirmDialog.kt:19` | 详情多选 →「删除」 | ✅ 已测 |
| 调整网格列数（列表 Picker 版） | `ui/components/GridColumnSizeDialog.kt:26` | 首页「更多」→「网格列数」 | ✅ 已测 |
| 调整网格列数（Slider 版） | `ui/components/AppBarMenuHelper.kt:417` | 详情「更多」→「网格列数」 | ✅ 源码 |
| 安全模式说明 | `ui/components/AppBarMenuHelper.kt:479` | 「更多」→ desc「安全模式说明」 | ✅ 源码 |

### 1.2 锚点（实机 dump 核实，2026-11-09）

**Albums 首页**
- content-desc：`选择` `排序` `更多` `添加` `标签抽屉` `生成测试相册`(debug) `创建新相册`
- 唯一文本：`YuMoBox` `主要相册` `我的相册` `所有` `视频` `分类相册` `创建新相册`
- debug 状态条：`相册 | 选中N | 相册M | <打开的覆盖层>`

**更多菜单（实测展开态）**
- 文本：`网格列数` `安全模式` `刷新` `设置` `关于`；desc `安全模式说明`
- 实测坐标：设置 `[661,747][739,802]`、关于 `[661,879][739,934]`（自动化请现取 bounds，勿硬编码）

**多选态**
- 顶栏：`取消` `全选`；文本 `已选择 N 项`
- 列表底栏：`删除` `重命名` `设为私密` `取消私密` `编辑相册` `更多`（desc=文本）
- 详情底栏：`分享` `添加到` `删除` `编辑标签` `更多`
- 详情二级栏：`添加水印` `临时展示` `设为当前时间`

**AlbumDetail**
- desc：`返回` `选择` `排序` `更多` `标签管理` `快滚胶囊`(debug常驻) `预览` `已选择`
- 空态：`这里空荡荡的`；过滤空：`标签过滤没有显示内容` + `点击清除标签`

**对话框**
| 对话框 | 锚点 |
|---|---|
| 创建新文件夹 | `创建新文件夹` `请输入文件夹名称` `取消` `确定`（原生 EditText） |
| 重命名相册 | `重命名相册` `新名称` `取消` `重命名` |
| 确认删除 | `确认删除` `取消` `删除`（正文含「确定要删除选中的 N 个文件吗？」） |
| 网格列数（列表版） | `调整相册列表网格列数（竖屏）`；`当前选择: N 列`；`取消` `确定` |
| 网格列数（通用版） | `调整网格列数（横屏/竖屏）`；`当前选择: N 列` |
| 安全模式说明 | `说明` `我知道了` |

### 1.3 关键坑
- 首页「主要相册」三张卡 `所有/视频/分类相册` 是**虚拟相册**，不是真实文件夹。
- 分类相册未配置时点它会**改跳 AlbumEdit**（`SelectionActionsImpl` 预期行为，不是 bug）。
- 「设为私密」只有相册含**子文件夹**才弹 `PrivateAlbumConfirmDialog`，否则静默切换。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试
| 测试类 | 用例数 | 层 | 测什么 |
|---|---|---|---|
| `media/AlbumMembershipTest.kt` | 18 | 纯 JVM | 移动后相册归属、虚拟相册离开、目录名映射 |
| `feature/album/manager/AlbumLoadManagerTest.kt` | 5 | 纯 JVM | `sortAlbumsPure` 等相册加载/排序 |
| `media/MediaManagerQueryTest.kt` | 10 | Robolectric | MediaStore 查询、私密文件夹扫描、排序 |
| `ui/components/DeleteConfirmDialogTest.kt` | 4 | Compose+Robolectric | 确认删除对话框回调 |
| `ui/components/GridColumnSizeDialogTest.kt` | 4 | Compose+Robolectric | 网格列数边界 2–8 |

### 2.2 缺口（界面级未覆盖）
- Albums 首页、AlbumDetail、排序菜单、更多菜单、首页/详情多选态：**界面零覆盖**（底层有单测）。
- 创建新文件夹、重命名相册、网格列数 Slider 版、安全模式说明：**无测试**。
- `ScreenManager.handleBackPress()`（`ui/ScreenManager.kt:60`）：**零覆盖**。注意签名返回 `Unit`，不是布尔，测试不要按 true/false 设计。

### 2.3 命令
```bash
# 相册相关单测
./gradlew :app:testDebugUnitTest --tests "*Album*" --tests "*MediaManagerQuery*"
# 特定对话框
./gradlew :app:testDebugUnitTest --tests "*GridColumnSizeDialog*"
# 只编译测试代码查语法
./gradlew :app:compileDebugUnitTestKotlin
# 无头全量
CI=1 ./run-tests.bat
```
> 永远用 `testDebugUnitTest`；`./gradlew test` / `testReleaseUnitTest` 会因 schema 只在 debug assets 而挂。

---

## 3. 无人调试 SOP（仅本模块）

### 3.1 前置
```bash
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
ACT=com.example.yumoflatimagemanager.MainActivity
$ADB wait-for-device
$ADB shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do
  $ADB shell pm grant $PKG android.permission.$p
done
$ADB shell settings put system accelerometer_rotation 0
$ADB shell settings put system user_rotation 0
$ADB shell cmd uimode night no
```

### 3.2 造数据（相册为空时详情/大图进不去）
1. 首页右侧 FAB desc「生成测试相册」（≈959,1729，图形「AI」）
2. 选档位 `50 / 200 / 500 / 1000 张`
3. 等 8–12s → 出现 `DebugAlbum_50_<ts>`
- 清理：`$ADB shell rm -rf /sdcard/Pictures/DebugAlbum_*` 后重启 app。

### 3.3 观察-操作-再观察闭环
```
dump → 取带 content-desc/text 的节点 bounds 中心点 → tap
     → 重新 dump → 断言旧唯一锚点消失 且 新唯一锚点出现
```
- 每次 tap 后必须重新 dump，`sleep 1~3`（相册扫描异步）。
- 坐标来自 dump 的 bounds 中心点，不目测截图。
- 文本用**精确相等**：`排序` 既是顶栏 desc 又是菜单标题；`更多` 顶栏和底栏都有。

### 3.4 本模块常用路径
| 目标 | 命令序列 |
|---|---|
| 首页 | 冷启动即到 |
| 排序菜单 | tap desc `排序` |
| 更多菜单 | tap desc `更多` |
| 网格列数 | 「更多」→ tap 文本 `网格列数` |
| 首页多选 | tap desc `选择` |
| AlbumDetail | tap 相册卡（y≈1291） |
| 详情多选 | 详情 tap desc `选择` → 点图 |
| 创建文件夹 | tap FAB desc `添加`（输入坑见 §3.6） |
| 重命名相册 | 「选择」→ 点相册卡 → 底栏 `重命名` |

### 3.5 卡住判定（命中即暂停报告）
1. 连续 2 次 dump 一致（排除时间/坐标）且点击无效。
2. ANR/Crash：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。
3. 被弹回系统设置页/桌面 → 回 §3.1 重授权。
4. 前台不是目标：`$ADB shell dumpsys window | grep mCurrentFocus`。

### 3.6 输入类坑
- **拼音劫持**：`input text "demodir"` 会进 Gboard 拼音区，未提交时 EditText 为空。可靠做法：`input text` 后 **`input keyevent 66` 提交**，再点「确定」。
- **软键盘遮挡**：输入完先 `input keyevent 4` 收键盘，再 dump 取按钮坐标。

### 3.7 黑名单
- 任何删除确认按钮（`确认删除`→`删除`）、`清空全部`。
- 语义不明的图标（宁可换路径，别猜坐标）。
