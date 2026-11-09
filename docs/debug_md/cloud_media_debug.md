# 云媒体（同步盘）· 无人调试手册

> 模块范围：云端相册**只读显示**（主页云相册、详情页云图缩略图）、云图缩略图渲染与缓存。
> 基线：探索采样自 debug 0.6.5 (versionCode 45) ｜ AVD API 34 ｜ 源码核实 2026-11-09。
> 通用方法见 `common_debug.md`；配置类文件的双向同步见 `cloud_sync_debug.md`（本文件只管**照片媒体**）。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单（只记最短路径）

| 界面/组件 | 入口 |
|---|---|
| 云相册 | 主页「我的相册」区（与本地自定义相册同列），名字为云端目录名 |
| 云图网格 | 点云相册进入详情页，格子显示云端缩略图 |
| 云相册封面 | 主页相册卡片，封面取该相册第一张云图的缩略图 |

### 1.2 锚点（源码 + 实机 dump 核实）
- 云相册在主页「我的相册」区，卡片标题 = 云端 `album/` 下的目录名。
- 进入云相册详情：顶栏标题 = 相册名；网格 content-desc = 云端文件名（如 `seed_0.png`）。
- 实机 dump 确认（2026-11-09）：云相册「云测试」出现于「我的相册」，计数「3 个项目」；详情页 3 个缩略图 content-desc 依次 `seed_2/seed_1/seed_0`。

### 1.3 关键行为（流程级）
- 云端组织：`{ROOT}/album/{相册名}/`；`album/` 下的目录**即已接入的相册**，主页自动显示（本地相册 ∪ 云端 `album/` 目录）。
- **当前仅只读**：显示云相册与缩略图；**不下载原图、不上传、不写云端**（P0）。云图在代码里是"本机无文件"的项。
- **未下载云图**：分享/复制/移动/删除/加水印/改时间等依赖本地文件的操作会被**拦截并提示**（不会崩、不会静默出错）。
- 排序：云图按云端 `fileSystemInfo.createdDateTime`（上传时写入的**拍摄时间**）排序，不是上传时间。下载回本地后会经 EXIF/mtime 写回保序（P1）。
- **隔离**：Debug 根 `YuMoBox_Debug` / 正式 `YuMoBox`，云端目录同名、互不相通（同 `cloud_sync_debug.md`）。

---

## 2. 测试覆盖与缺口

### 2.1 已有覆盖
- 纯逻辑：云目录/子项 → 缓存模型与云图项的映射、拍摄时间取值（优先客户端 `createdDateTime`）、相册 id 与 driveId 互转。
- Robolectric：云图 `ImageItem` 往返（字段不丢）、云相册并入主页列表、合成 uri 与标签云图槽一致性。
- 命令与框架见 `test_framework_debug.md`。

### 2.2 缺口
- 真实端到端（云相册显示、缩略图渲染）：需真实账号 + 联网，**无法无人化**；用 §3 的播种流程手动验。
- 下载/上传/释放空间：P0 未实现，暂无覆盖。

---

## 3. 无人调试 SOP（仅本模块）

### 3.1 前置
见 `common_debug.md` §2.1；且**必须已登录 OneDrive**（登录流程见 `login_debug.md`）。

### 3.1b 用 PC 上的 OneDrive 镜像核对云端（强推）
开发机装了 OneDrive 桌面客户端时，云端 `YuMoBox_Debug/` 会镜像到本地
`C:\Users\<用户>\OneDrive\YuMoBox_Debug\`（含 `album/`、`config/`、`tags/` 等）。
**可直接用文件管理器看/核验云端长相**，比 adb 截图快得多；甚至可往 `album/<相册名>/`
里丢文件造测试数据（等价于"倒入一张云图"，App 重新同步后会显示为云相册）。
注意这是**云端镜像**（写它等于写云端），操作前确认。

### 3.1c 点击坑
图标按钮的点击坑见 `common_debug.md` §1.2（点 `content-desc` 节点，别点文字标签）。

### 3.2 端到端验证（播种 → 看 → 清理）
云端**默认没有** `album/` 目录，直接看主页看不到云相册。用 debug 探针播种一个：

```
# 播种：在 {ROOT}/album/云测试/ 建 3 张图，createdDateTime 依次 2019/2020/2021
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity --es mode seed
adb logcat -d -s CloudSyncProbe | grep RESULT        # 期望 seed=OK

# 看：重启 App → 主页「我的相册」应出现「云测试 / 3 个项目」
adb shell am force-stop <debug pkg>
adb shell am start -W -n <debug pkg>/com.example.yumoflatimagemanager.MainActivity
# 进云相册 → 详情页应见 3 张缩略图，desc 顺序 seed_2/seed_1/seed_0（按拍摄时间降序）

# 清理：删除播种的云相册
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity --es mode cleanAlbum
adb logcat -d -s CloudSyncProbe | grep RESULT        # 期望 clean=OK
```
- 见 `common_debug.md` §1 的 dump 取 content-desc / 断言方法；进云相册点卡片中心点。

### 3.3 地基探针（一次性，验 Graph 能力）
```
adb shell am start -n <debug pkg>/<debug pkg>.CloudSyncProbeActivity     # 默认 mode=probe
adb logcat -d -s CloudSyncProbe | grep RESULT
# 期望 createdDateTime readBack=MATCH；thumbnails list=200 c300=200(...) small=200(...)
```
全程只在 `{ROOT}/_probe/` 或 `{ROOT}/album/云测试/` 下操作并自动清理，**不碰正式版 `YuMoBox`**。

### 3.4 受控边界
- **只读**：P0 不写云端（除探针的播种/清理）。查看云相册、缩略图不产生云端写。
- 探针 `seed` / `cleanAlbum` 是**对外部系统写**（建/删云端目录），执行前确认；自动化默认不触发。
- 未登录态：主页无云相册（只读缓存也空），不报错。

### 3.5 卡住判定（命中即暂停报告）
1. 见 `common_debug.md` §5。
2. 已登录、云端确有待显示相册，但主页无云相册 → 看 `MediaCloudRepository` 日志；若「0 个相册」而云端确有 → 列目录 `$select` 缺 `folder` 之类字段（会误判目录为文件），暂停报告。
3. 云相册出现但缩略图全空 → 缩略图拉取失败（限流/鉴权）；看日志是否有 429/401。
4. 长停在加载 → 网络/账号，报告。

### 3.6 黑名单
- 探针 `seed` / `cleanAlbum`（真实云端写/删），默认不自动化。
- 任何登录确认（输入账号 / 密码）。

### 3.7 双向 reconcile 验证（本地新增自动上传）
1. 先接入一个相册（主页长按选中 →「更多」→「接入云端」），等云端出现同名目录。
2. 往该相册本地目录拷一张新图并触发扫描（`cp` + `am broadcast ... MEDIA_SCANNER_SCAN_FILE`）。
3. 设置页点「立即同步」→ 日志 `MediaSyncReconciler: 双向 reconcile：上传 1，下载 0`。
4. 探针 `listAlbum` 复核云端文件数 +1。
- 释放过的相册（RELEASED）不会自动回拉云端独有图；固定到本机（PINNED）会。
- 相册详情「更多」只有**已接入**云端时才出现「固定到本机 / 释放空间」。
