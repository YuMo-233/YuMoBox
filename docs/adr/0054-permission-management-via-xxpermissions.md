# 0054: 权限管理迁移到 XXPermissions 框架

**Status: accepted**

## 背景

原权限管理是自己手写的一层 `PermissionsManager` + `ActivityResultContracts.RequestMultiplePermissions` 裸 launcher，按 SDK 手动分档（13+ READ_MEDIA_*、Q~S READ_EXTERNAL_STORAGE、<Q READ+WRITE），并单独处理 MANAGE_EXTERNAL_STORAGE。问题：

1. **分档逻辑自己维护**：Android 13/14 的 READ_MEDIA_VISUAL_USER_SELECTED、各 OEM 的权限页跳转差异都要自己兜。
2. **永久拒绝判定不可靠**：用 `shouldShowRequestPermissionRationale` 裸判，首次调用恒 false，会误判成「不再询问」，引导用户去设置页时其实还能弹窗。
3. **拒绝后无引导**：纯拒绝只弹一句提示，用户无从恢复。

调研对比后选 [XXPermissions](https://github.com/getActivity/XXPermissions)（28.3）。它是纯 Kotlin/Java 的轻量权限封装，无重型传递依赖，内置分档、OEM 跳转、永久拒绝判定。

## 决定

**全量迁移**（媒体权限 + MANAGE_EXTERNAL_STORAGE 都走框架），`PermissionsManager` 内部换实现，对外调用点尽量保持不变。

### 依赖

`app/build.gradle.kts`：`implementation("com.github.getActivity:XXPermissions:28.3")`，jitpack 仓库项目已在 `settings.gradle.kts` 配置，无需新增。

依赖树核实干净：`XXPermissions:28.3 → androidx.fragment:1.0.0→1.3.6`（与项目既有版本收敛，无冲突）+ `DeviceCompat:2.6`，**无新增重型库**。

### 宿主 Activity 基类

`MainActivity` 由 `ComponentActivity` 改为 `AppCompatActivity`。原因：XXPermissions 在 `FragmentActivity` 子类宿主上走 androidx fragment 分支申请权限；若宿主不是，会回落系统 `app.Fragment` 分支，在部分机型触发 `AbstractMethodError`（上游 issue #371）。

### 分两批请求（硬约束）

`MANAGE_EXTERNAL_STORAGE` **不能与媒体权限同批请求**——框架内部 `checkSelfByRequestPermissions` 会抛 `IllegalArgumentException`。故：
- `mediaPermissions()` → `getReadMediaImagesPermission()` + `getReadMediaVideoPermission()`，一批。
- `manageAllFilesPermissions()` → `getManageExternalStoragePermission()`，单独一批（框架跳系统设置页，返回回调）。

### 永久拒绝判定：必须由框架发起请求

框架的 `isDoNotAskAgainPermissions` 依赖内部 `AlreadyRequestPermissionsManager` 记录了「本次运行通过 XXPermissions 申请过该权限」。若某权限仍走裸 launcher 申请，框架没有记录，`shouldShowRequestPermissionRationale` 恒 false → 永久拒绝误判。

因此**媒体权限请求也必须切到框架**：`PermissionsManager.requestMediaPermissions(activity, onResult)` 内用 `.permissions(mediaPermissions()).request(...)`，回调里 `deniedList.isEmpty()` 判授予，否则用 `isDoNotAskAgainPermissions(activity, deniedList)` 得到 never。

### 调用点改动

- `MainActivity.kt`：`CheckAndRequestPermissions` 内媒体与管理权限均改为调 `PermissionsManager.requestMediaPermissions` / `requestManageAllFilesPermission`（回调式）。
- 删除旧裸 launcher 链路：`MainActivity.permissionLauncher` 字段、`MainViewModel.permissionLauncher` 字段及 `onLaunchPermissions` 传参、`MediaActionsImpl` 构造参数与 `requestPermission()` override、`MediaActions.requestPermission()`。
- 删除死代码：`PermissionsManager.registerMediaPermissionLauncher`、`getPermissionsToRequest`、`isMediaPermanentDenied`，以及只写不读的 `permission_prefs` / `manage_all_files_granted` preference。

### 拒绝 UI

统一走 `AppMessageBus.showAction`（永久拒绝 →「去设置」按钮，点击 `startPermissionActivity` 跳系统权限页）、`AppMessageBus.show`（普通拒绝，仅提示）。符合「全应用只有一个提示条」硬规则。

## 实测

### R8 单任务耗时（同机 A/B，`:app:minifyReleaseWithR8 --rerun --profile`，干净环境）

| 版本 | 三次实测 | 均值 |
|---|---|---|
| 基线（HEAD，无 XXPermissions） | 89.36s / 73.88s / 62.21s | ~75s |
| 迁移后 | 55.81s / 50.65s / 47.98s | ~51s |

基线 ~75s，预算 +5% ≈ +2.4~2.7s。迁移后**反而快约 1/3**，远低于红线。

原因：XXPermissions AAR 自带窄 proguard（3 条成员 keep，不锁 seeds，R8 增量极小）；同时旧裸 launcher 链路的删除抵消了新增类。之前测到的 1m56~2m18s 是低内存（FreeMB<1.3GB）+ daemon 争用噪声，不可信——判据必须干净环境，见 ADR 0053。

### 功能验收（真机 vivo，走真实权限询问不带 -g）

- **正路径**：启动 → 跳 MANAGE_EXTERNAL_STORAGE 设置页开开关 → 回 app 弹媒体权限弹窗 → 允许 → 首页加载 9951 项目。冷启动 COLD 1446ms。
- **永久拒绝路径**（本次修复的核心缺陷）：点「禁止且不再询问」→ 出现提示条「需要存储权限来显示图片」+「去设置」按钮 → 点「去设置」→ 前台变 `com.android.permissioncontroller/.permission.ui.GrantPermissionsActivity`（系统权限页），全链路通。
- 全量单测 `CI=1 ./run-tests.bat` → 通过。

## 代价

- `MainActivity` 引入 AppCompat 基类（项目本已依赖 appcompat，无新增体积）。
- 权限逻辑集中到 `PermissionsManager` 一层，后续换实现只动这一个文件。

## 相关

- ADR 0053（R8 单任务提速）：本 ADR 的 R8 测量沿用其干净环境判据。
