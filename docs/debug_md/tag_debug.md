# 标签管理 · 无人调试手册

> 模块范围：标签抽屉、标签增删改查、引用标签、子标签相册、标签虚拟相册、标签选择/子标签网格选择、标签组管理。
> 基线：debug 0.6.4 (versionCode 44) ｜ AVD API 34 ｜ 实机核实 2026-11-09。
> 来源：融合 `docs/debug_map.md` §1/§2/§4/§5 与 `docs/testing_handbook.md` §2/§3，按源码与实机 dump 校正。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单（包根 `com.example.yumoflatimagemanager`）

| 界面 | 类文件 | 入口 | 验证 |
|---|---|---|---|
| 标签管理抽屉 | `ui/drawer/TagManagerDrawer.kt:105`（挂载 `MainActivity.kt:883`） | 首页左下 FAB desc「标签抽屉」(≈121,2153) | ✅ 实机 dump |
| 标签组导航栏 | `ui/drawer/components/TagGroupNavigationBar.kt` | 抽屉内组条 | ✅ 源码 |
| 重命名/删除标签对话框 | `ui/components/TagDialogs.kt:19` / `:103` | 抽屉标签项 desc「重命名」/ 左滑 | ✅ 源码 |
| 添加引用标签 | `ui/drawer/components/AddTagReferenceDialog.kt:31` | 标签项 desc「添加引用」 | ✅ 源码 |
| SubTagAlbumScreen 子标签相册 | `ui/screens/SubTagAlbumScreen.kt:63` | 抽屉标签项 desc「子标签相册」(zIndex 200) | ✅ 源码 |
| TagVirtualAlbumScreen 标签虚拟相册 | `ui/screens/TagVirtualAlbumScreen.kt:61` | 子标签卡点击(zIndex 250) / 「进入虚拟相册」 | ✅ 源码 |
| TagSelectionScreen 选择标签 | `ui/screens/TagSelectionScreen.kt:51` | 详情多选→「编辑标签」(zIndex 300) | ✅ 源码 |
| TagSelectionGridScreen 子标签网格 | `ui/screens/TagSelectionGridScreen.kt:52` | 选择标签页 desc「子标签网格选择」 | ✅ 源码 |
| 新建标签组 | `TagGroupNavigationBar.kt:273` | 抽屉「+」desc「新建标签组」 | ✅ 实机 dump |
| 编辑标签组 | `TagGroupNavigationBar.kt:308` | **双击非默认标签组**（默认组不响应） | 📄 源码 |
| 标签组管理帮助 | `TagGroupNavigationBar.kt:484` | 「展开管理」→ desc「帮助」 | ✅ 源码 |
| 创建标签教程 | `TagManagerDrawer.kt:411` / `TagSelectionScreen.kt:466` | 搜索框为空点 desc「创建标签」 | ✅ 源码 |
| 引用标签排序 | `ui/dialog/ReferenceTagSortDialog.kt:35` | ❌ **死代码，不可达** | 已核实 |
| 标签数据迁移 | `ui/components/TagMigrationStatusIndicator.kt:242` | ❌ **未接线，不可达** | 已核实 |

### 1.2 锚点（实机 dump 核实，2026-11-09）

**标签抽屉（展开态实测）**
- 顶部：`标签管理`；desc `重置标签状态`（**注意：不是关闭按钮**）
- 分组：`未分组` `未分类` `暂无标签`
- 搜索：`搜索标签…`；desc `清除搜索` `创建标签`
- 组管理：`新建标签组` `展开管理` `标签组管理` `帮助` `完成`
- 标签项：文本=标签名；desc `子标签相册`(仅有子标签时) `展开`/`折叠` `重命名` `添加引用` `已激活`/`已排除` `移除引用` `拖拽排序`；左滑 desc `删除`
- debug 状态条：`… | 标签抽屉`；关闭抽屉点右侧遮罩（≈980,1200），**不要点右上角「重置标签状态」**

**覆盖层**
| 界面 | 锚点 |
|---|---|
| SubTagAlbumScreen | desc `关闭` `排序` `查看子标签`；文本=标签名、`(N)`、`暂无子标签`、`N 个项目` |
| TagVirtualAlbumScreen | desc `返回` `选择` `排序` `更多` `安全模式说明` `标签抽屉`；文本=标签名、`暂无图片` |
| TagSelectionScreen | desc `关闭` `清除搜索` `创建标签` `子标签网格选择` `展开`；文本 `选择标签` `搜索标签…` `有引用标签的本体标签` `无引用标签的本体标签` `移除` `取消` `确定` |
| TagSelectionGridScreen | desc `返回标签列表` `已选中` `进入虚拟相册`；文本=父标签名、`暂无子标签` `移除` `取消` `确定` |

**对话框（实测：新建标签组）**
- `新建标签组` `标签组名称` `创建` `取消`
- 重命名标签：`重命名标签` `确定` `取消`
- 添加引用：`选择要引用的标签` `取消`
- 标签组管理帮助：`标签组管理` `筛选标签` `管理标签组` `编辑标签组` `知道了`
- 创建标签教程：`创建标签教程` `请在搜索框中输入标签名称，然后点击加号按钮创建标签` `不再显示此教程` `我知道了`

### 1.3 关键事实（源码核实）
- **删除标签不走确认框**：左滑 → 点删除按钮 → `deleteTagWithUndo(tag)`（`TagViewModelNew.kt:191` → `TagCrudManager.kt:209`），给 `已删除 X` + `撤回` Snackbar（`MainActivity.kt:1034-1051`）。`DeleteTagDialog` 存在但抽屉主路径未接线。
- **「重置标签状态」直接执行不弹框**：`TagManagerDrawer.kt:314-324` 的 `onResetClick`，有筛选则 `clearTagFilters()`，否则 `clearAllTagFilters()`；`showResetDialog` 未传入（默认 false）。
- **死代码确认**：`showReferenceTagSortDialogForParent` 全仓仅定义处（`TagViewModelNew.kt:832`），无调用点；`TagMigrationStatusIndicator` / `MoveDialog` / `TagSelectionDialog` / `OperationResultDialog` / `AllMediaScreen` / `SlideSelectionDemo` 均无引用。
- 「子标签相册」入口**需该标签有引用/子标签**才出现。

---

## 2. 测试框架 / Gradle task / 已有用例

### 2.1 相关已有测试（9 类，共 110 @Test，均数据层）
| 测试类 | 用例数 | 层 |
|---|---|---|
| `data/local/TagDaoTest.kt` | 23 | Robolectric + Room |
| `data/model/TagDataTest.kt` | 17 | 纯 JVM |
| `data/model/TagDataJsonTest.kt` | 4 | 纯 JVM |
| `data/model/TagFileManagerTest.kt` | 14 | Robolectric |
| `data/model/TagGroupFileManagerTest.kt` | 9 | Robolectric |
| `data/model/TagRecycleManagerTest.kt` | 7 | Robolectric |
| `feature/tag/manager/TagRecycleArchiverTest.kt` | 8 | 纯 JVM |
| `feature/tag/manager/TagSortOperationsTest.kt` | 15 | 纯 JVM |
| `feature/filter/manager/FilterEngineTest.kt` | 13 | 纯 JVM |

### 2.2 缺口（界面级全无覆盖）
标签抽屉(#11)、SubTagAlbum(#12)、TagVirtualAlbum(#13)、TagSelection(#15)、TagSelectionGrid(#16)、重命名标签(#31)、删除标签 Snackbar(#32)、添加引用(#33)、新建/编辑标签组(#36/#37)、帮助(#38)、教程(#39)、重置标签状态(#35)：**全部 TODO**。死代码 #34/#46 不测。

### 2.3 命令
```bash
# 标签数据层
./gradlew :app:testDebugUnitTest --tests "*Tag*" --tests "*FilterEngine*"
# 单个类
./gradlew :app:testDebugUnitTest --tests "*TagFileManagerTest"
# 无头全量
CI=1 ./run-tests.bat
```

---

## 3. 无人调试 SOP（仅本模块）

### 3.1 前置（同全局）
```bash
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'
ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
PKG=com.example.yumoflatimagemanager.debug
$ADB shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
for p in READ_MEDIA_IMAGES READ_MEDIA_VIDEO READ_MEDIA_VISUAL_USER_SELECTED; do
  $ADB shell pm grant $PKG android.permission.$p
done
$ADB shell settings put system accelerometer_rotation 0
$ADB shell cmd uimode night no
```

### 3.2 造数据（标签需手工注入或 UI 创建）
- UI 创建：抽屉 → 搜索框输入标签名 → `input keyevent 66` 提交 → 点 desc「创建标签」。
- 子标签入口需标签有引用：可手工写 `/sdcard/YuMoBox/tags/tag_N.json` 的 `referencedTags`（UGC 数据，非代码改动）。

### 3.3 观察-操作-再观察闭环
```
dump → 取 desc/text 节点 bounds 中心点 → tap → 重新 dump → 断言旧锚点消失 且 新锚点出现
```
- 每次 tap 后重新 dump，`sleep 1~2`。

### 3.4 本模块常用路径
| 目标 | 命令序列 |
|---|---|
| 标签抽屉 | 首页 tap desc `标签抽屉` |
| 创建标签 | 抽屉 → 搜索框输入 → 点 desc `创建标签` |
| 创建标签教程 | 抽屉搜索框为空 → 点 desc `创建标签`（首次必弹） |
| 新建标签组 | 抽屉 tap desc `新建标签组` → 文本 `新建标签组/标签组名称/创建/取消` |
| 编辑标签组 | 同 shell 连发两次 tap 非默认组：`$ADB shell "input tap X Y; input tap X Y"` |
| 子标签相册 | 抽屉 → 标签项 desc `子标签相册`（仅当有引用/子标签） |
| 标签虚拟相册 | SubTagAlbum → 点子标签卡 |
| TagSelectionScreen | 详情多选 → `编辑标签` |
| 子标签网格 | TagSelectionScreen → desc `子标签网格选择` |
| 添加引用 | 标签项 desc `添加引用` → `选择要引用的标签` |
| 关闭抽屉 | tap 右侧遮罩（≈980,1200） |

### 3.5 卡住判定（命中即暂停报告）
1. 连续 2 次 dump 一致且点击无效。
2. ANR/Crash：`$ADB logcat -d | grep -E "FATAL EXCEPTION|ANR in"`。
3. 被弹回桌面/系统页 → 重授权。

### 3.6 本模块专属坑
- **标签左滑删除没有确认框** → 滑完立即删。误滑 = 直接丢数据，务必先确认目标行 bounds。
- **抽屉右上角 ✕ 是「重置标签状态」不是关闭** → 直接执行清空筛选/展开态，不弹框。关抽屉点右侧遮罩。
- **默认组「未分组」双击无反应** → `isDefault` 直接 return；编辑组只对自建组生效；双击必须同 shell 连发。
- **「子标签相册」按钮需有引用/子标签才出现** → 空标签看不到入口。
- 创建标签教程首次必弹 → 勾 `不再显示此教程` 后不再拦。

### 3.7 黑名单
- 标签项左滑后的 `删除`（直接丢数据）、`清空全部`。
- 抽屉右上角 desc `重置标签状态`（直接执行，不清空数据但清筛选态，容易误判）。
