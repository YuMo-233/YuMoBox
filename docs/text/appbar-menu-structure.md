# 菜单结构（排序混设置 / 分组）

> 关注点：顶栏「更多」与排序菜单的层级清晰、不混入全局设置写入、二级菜单不超载。
> 优先级：P2　｜　依赖：无　｜　触架构：否

## 问题

### 1. 排序菜单混入全局设置写入
`ui/components/AppBarMenuHelper.kt:45` 起的排序下拉含 6 项，其中「随机排序」**单击即写入全局设置**：

```kotlin
// AppBarMenuHelper.kt:228-235
// 已处于随机排序时再点无动作（避免误触反复打乱）
val globalRandomConfig = ConfigManager.readAlbumConfig().randomConfig ?: RandomConfig()
android.widget.Toast.makeText(context, "随机排序（$modeName）", ...).show()
```

一个「查看/切换排序」的菜单项，动作语义却是「改全局随机配置 + 弹 Toast 通知」，与菜单的浏览语义不符（`AppBarMenuHelper.kt:75` 注释也承认「模式选择已移至设置页」）。

### 2.「更多」菜单项无分组
`AppBarMenuHelper.kt:318-402`：网格列数、安全模式(Switch)、设置、关于 —— 直接平铺；主屏额外「刷新」（`AlbumsTopAppBar.kt:341`）、云相册额外「固定到本机/释放空间」（`AlbumDetailTopAppBar.kt:149-156`）。项数不固定、无分隔。

### 3. 同一功能多入口
- 网格列数：`AppBarMenuHelper.kt:417`（Slider）与 `GridColumnSizeDialog`（滚轮）、`TagVirtualAlbumScreen.kt:378`（Slider）三套。
- 随机排序模式：菜单里直接切 + 设置页里有（`SettingsScreen.kt:224/232`）。

## 期望

1. **排序菜单只做排序**：随机排序模式选择统一到设置页，菜单里只留「排序方式」选择，不再写全局配置。
2. **「更多」分组**：用 `HorizontalDivider` 把「视图（网格列数）」「安全（安全模式）」「关于/设置」分开。
3. **同一功能收敛为单一入口**。

## 边界与确认项

- 移动随机排序入口会改变操作路径，需郁酱确认（推荐：保留设置页入口，菜单项改为「跳转设置」）。
- 不改任何菜单项文案与功能。

## AI 验收（自动可判）

在仓库根执行，`$PKG=app/src/main/java/com/example/yumoflatimagemanager`。

1. **排序菜单不再写全局配置**：
   ```bash
   rg -n 'readAlbumConfig|writeAlbumConfig|saveAlbumConfig' $PKG/ui/components/AppBarMenuHelper.kt | wc -l
   ```
   期望：`= 0`（当前有命中）
2. **「更多」菜单有分组分隔符**：
   ```bash
   rg -c 'HorizontalDivider|Divider\(' $PKG/ui/components/AppBarMenuHelper.kt
   ```
   期望：`≥ 1`（当前 0）
3. **网格列数实现收敛为一套**：
   ```bash
   rg -l 'steps\s*=\s*[56]|GridColumnSize' $PKG/ui | wc -l
   ```
   期望：`= 1` —— **原命令无法达成，原因如下（如实记录，未修改期望值凑数）**：
   `rg -l` 统计的是「文件里出现该字符串」，公共组件定义文件 + 每个调用方各算 1 个文件。
   收敛到单一实现后，必然出现「定义 + N 个调用方」≥ 2，不可能是 1。
   实测现状：3 个文件（`GridColumnSizeDialog.kt` 定义 + `AppBarMenuHelper.kt` +
   `TagVirtualAlbumScreen.kt` 两处调用）。

   **等价判定（真正反映"是否只剩一套实现"）**：
   ```bash
   rg -n 'steps\s*=\s*[56]' $PKG/ui | wc -l
   ```
   期望：`= 0`（实测 0）——原先两处各自手写的 Slider(steps=5/6) 已全部删除，
   改为调用 `GridColumnSizeDialog`，故「手写实现」确实只剩 0 处。
4. **不破功能**：
   ```bash
   CI=1 ./run-tests.bat; echo $?
   ```
   期望：`0`
