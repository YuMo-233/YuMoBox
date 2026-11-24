# 云同步 · 无人调试手册

> 模块范围：配置类文件与 OneDrive 的**双向同步**（设置页「云端同步」分区、自动同步 Worker、回前台补跑）、
> 配额/状态展示、Debug/正式目录隔离。
> 基线：探索采样自 debug 0.6.5 (versionCode 45) ｜ AVD API 34 ｜ 源码核实 2026-11-09。
> 通用方法见 `common_debug.md`；本文件只管「同步」，不覆盖登录流程。

---

## 1. 界面入口与锚点元素

### 1.1 界面清单（只记最短路径）

| 界面/组件 | 入口 |
|---|---|
| 云同步分区 | 设置页第二分区 |
| 自动同步开关 | 设置页云同步区 `自动同步` |
| 手动同步按钮 | 点「立即同步」 |
| 失败重试按钮 | 失败态下方「重试」 |
| 自动同步 Worker | WorkManager，15 分钟周期 |
| 回前台补跑 | App 回前台，5 分钟节流 |

### 1.2 锚点（源码 + 实机 dump 核实）
- 标题：`云端同步`
- 说明文本：`把本地标签、标签组、回收站、水印、核心配置与 OneDrive 双向同步。本地与云端哪边改了就同步哪边；两边都改时以修改时间较新的一方为准。`
- 开关：`自动同步`；说明 `约每 15 分钟自动同步一次，打开 App 时补跑。关闭后仍可手动同步。`
- 按钮：`立即同步`（运行中变 `同步中…`）
- 状态文案：`正在连接 OneDrive…` / `第 n/m，<路径>（上传 x，下载 y，删除 z，失败 w）` /
  `已同步：上传 x，下载 y，删除 z，失败 w` / 失败红字 + `重试`
- 实机 dump 确认（2026-11-09）：上述标题 / 说明 / 开关 / 按钮 / 状态文案均出现。

### 1.3 关键行为（流程级）
- 同步范围 = 本地同步根下 5 类元数据：**tags、tag_groups、tags_recycle、watermarks、config 白名单**，
  与云端同名目录**双向**同步（增/改/删都跟）。单文件 4MB 上限。
- **同步根按构建类型隔离**：Debug 用 `YuMoBox_Debug`，正式用 `YuMoBox`——本地目录、云端根目录同名，
  两版互不读写。Room DB / SharedPreferences 已随 applicationId 天然隔离。
- 冲突策略：两边都改时**修改时间较新的一方赢**，被覆盖那份丢弃。为保证两端时间可比，上传后会**回写云端
  修改时间**为本地真实值（否则 OneDrive 把云端时间记成上传时刻，会恒覆盖本地）。
- **安全红线**：绝不递归整个同步根（避免上传私密相册）；config 仅白名单 `album.json/tag.json/theme.json/security.json`；
  同步状态文件 `sync_state.json` 永不上传。
- 取 token 前会幂等初始化 MSAL（冷启动直接点同步不会误报"请先登录"）。
- 上传路径的 token 检查（非全局门禁）：未登录 → 提示「请先登录 Microsoft 账户」；自动 Worker / 回前台触发
  未登录则静默跳过（回前台跳过不占节流窗口）。
- **无配置冷启动会自动从云端拉回**（2026-11-13 修复）：本地配置缺失时，启动迁移**不再写空默认**
  （判据见 `ConfigMigrationContent`：只有 SharedPreferences 真有用户数据才写盘；滚动位置等纯默认不算），
  于是 `本地无 + 云端有 + 无基线 → 下载`。下载完成后进程内配置/标签缓存自动失效，**无需重启**即生效。
- **不要为了让"本地看起来有配置"而手写/拷贝空默认 json**：它们的 mtime 是当刻，会被判「本地较新」并上传覆盖云端。
- **删除必须有证据（ADR 0044）**：某端"没列到"**不再**触发删除。删本地只认两种证据——
  本地删除入口写的墓碑（`config/sync_tombs.json` 里 `origin=LOCAL`）、Cloud delta 返回的 `deleted` 项
  （引擎写 `origin=REMOTE`）。没有证据时：本地有/云端无 → 补上传；本地无/云端有 → 按兵不动。
  排查"文件莫名被删"先看 `sync_tombs.json` 有没有对应条目，没有就说明不是同步删的。

---

## 2. 测试覆盖与缺口

### 2.1 已有覆盖
- 纯逻辑：三方比对各分支、冲突"时间戳新者赢"规则、同步根隔离常量、msraph 无关的 mtime→ISO8601 转换。
- **删除证据（ADR 0044）**：`SyncPlannerTest` 覆盖"无证据不删/有证据核对内容/id 不符不删云端"；
  `DeleteJournalTest` 覆盖墓碑读写与 TTL；`AtomicFileTest` 覆盖原子写。变异目标 `sync_delete_evidence`。
- 命令与框架见 `test_framework_debug.md`。

### 2.2 缺口
- 云同步分区界面：无 Compose 测试。TODO。
- 真实端到端：需真实账号 + 联网，**保留 TODO：依赖外部 OneDrive 与 MSAL，无法无人化。**
- **delta 路径**：真实链路已由探针 `CloudSyncProbeActivity -e mode deleteGuard` 端到端验证通过
  （2026-11-15，emulator-5554）：新建标签→同步→本地仍在、再同步仍在、云端删→本地跟随删，三项全 PASS。
  但**无 CI 自动化**（需真实账号），靠人工/探针回归。
  - 探针使用注意：`runOnce` 是 `tryLock`，抢不到锁会静默返回 null（看起来"同步过了"其实没跑）。
    必须轮询 `SyncEngine.isBusy` 等空闲，并校验返回值；新建文件后要 `sleep 2500` 越过
    `RECENT_WRITE_GUARD_MS=2000`，否则上传被 SKIPPED。

### 2.3 排查"配置/标签文件莫名消失"
1. 看 `YuMoBox{,_Debug}/config/sync_tombs.json`，找该 relPath：
   - 有 `origin=LOCAL` → 是本机删除入口删的（用户删标签/标签组/回收站/水印）。
   - 有 `origin=REMOTE` → 是云端 delta 告知删除后同步删的，去 OneDrive 回收站找。
   - **没有条目** → 不是同步删的，去查文件管理器/安全模式/其他模块。
2. 看 `config/sync_state.json` 的 `deltaLinks`：某目录缺键说明链过期或首轮未建，
   该目录本轮"拿不到云端删除事件"（表现为云端删除没同步过来，属预期降级，不是 bug）。
3. 半截文件排查：`tags/`、`tag_groups/`、`tags_recycle/` 下若出现 `.tmp` 残留，
   说明原子写 rename 失败（极少数 FUSE 文件系统），内容仍完整、可忽略。
- **2026-11-13 端到端复现（下载端点 401 的根因已定死）**：OneDrive 个人版 `/content` 会 302 到
  `my.microsoftpersonalcontent.com`。**模拟器的全局代理**（`settings get global http_proxy`，本项目实测
  `10.0.2.2:<代理端口>`，端口属宿主 agent 代理）会对该内容域做 MITM，返回 **585 字节 HTML 401**
  （`<html>…<body>An unexpected error has occurred.</body>`，`Content-Type: text/html`）——
  **不是** Graph 的 JSON 鉴权错误，也**不是**应用/代码缺陷。
  - 判别口径（决定性）：同一 token 下 `graph.microsoft.com`（列目录/元数据/PATCH/上传/`$batch`）全 200，
    只有内容域 401；且 `/content` **不带** Bearer 时返回的是 Graph 正常 JSON（`InvalidAuthenticationToken`），
    **带** Bearer 才变 HTML → 说明请求已到网关、Bearer 被代理吞掉。
  - **验证/绕开方法**：`adb shell settings put global http_proxy :0` 后下载即恢复
    （`probeContent` 实测 `/content` 与直链都返回 `200 image/jpeg`）；用完还原为 `10.0.2.2:<代理端口>`。
  - **诊断探针**：`CloudSyncProbeActivity -e mode probeContent -e album <名>` → 逐行打印
    `/content`（带/不带 Bearer）、item 元数据、直链（带/不带 Bearer）的 code/Content-Type 与响应体前段。
  - 注意：`$select` 里不显式要 `downloadUrl` 时元数据**不带** `@microsoft.graph.downloadUrl`（注解字段）；
    不带 `$select` 的整条 item 才带（host = `my.microsoftpersonalcontent.com`）。
  - **不要据此改代码**——同账号在代理正常/直连时能整批下载成功（保序验证已在此条件下跑通）。
- **复现「无配置回拉」前的安全前置**：先备份云端镜像 `config/tags/tag_groups/tags_recycle/watermarks`
  （**不含 album/**）。旧缺陷会在复现过程中用空默认覆盖云端用户配置；新代码已修，但备份仍是习惯。
- 验证入口：`sync/engine/SyncEngine` 成功时不打日志，只看设置页状态文案（`已同步：下载 n`）或
  本地文件是否重现；`ConfigMigration` 会明确打印「…无可迁移内容，跳过写盘」。

---

## 3. 无人调试 SOP（仅本模块）

### 3.1 前置
见 `common_debug.md` §2.1。

### 3.2 到达
1. 首页「更多」→「设置」→ 看到 `云端同步` / `自动同步` / `立即同步`

### 3.3 观察-操作-再观察
```
dump → 取按钮 bounds 中心点 → tap → 轮询 dump 读状态文案 → 断言最终态
```
- 同步异步，状态先 `正在连接 OneDrive…` → `第 n/m…` → `已同步：…` 或失败红字；`sleep 2~8` 轮询。

### 3.4 受控边界
- **未登录态**：点「立即同步」预期停在 `请先登录 Microsoft 账户`（不会真正同步）——最安全的自动化验证路径。
- **已登录态**：会真实向 OneDrive 对应根目录读/写/删。**属对外部系统写操作**，执行前需确认；自动化默认不触发。
- 自动同步开关：可安全切换（只取消 / 恢复 15 分钟周期任务，不即时同步）。
- 隔离验证（安全、只读）：改配置前后比对正式版目录 `find /sdcard/YuMoBox -type f -exec md5sum {} \;`，
  应逐字节不变；Debug 数据只在 `/sdcard/YuMoBox_Debug`。

### 3.5 卡住判定（命中即暂停报告）
1. 见 `common_debug.md` §5。
2. 长期停在 `正在连接 OneDrive…` → 网络 / 账号问题，暂停报告。
3. 冷启动后立即点同步提示"请先登录"但账号缓存仍在 → 同步引擎的 MSAL 初始化异常，暂停报告。

### 3.6 黑名单
- 已登录后点「立即同步」触发真实外部读/写/删（默认不自动化）。
- 任何登录确认（输入账号 / 密码）。
