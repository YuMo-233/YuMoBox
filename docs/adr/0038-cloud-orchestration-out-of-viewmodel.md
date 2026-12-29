# 0038：云媒体编排外提为独立模块

**Status: accepted**

## 背景

云媒体（阶段二）的**编排**逻辑此前全部堆在 `MainViewModel`（约 350 行、20+ 方法）：
下载/上传进度、接入/取消接入、固定/取消固定、释放空间、删除云端备份、打开云图/云视频、
云清单刷新与云意图状态。它直接引用 `MsalAuthManager`、`GraphClientManager`、
`MediaCloudRepository`、`CloudThumbCache` 等 object，顺序被注释标为"必须这样"
（如"上传完成后必须刷新云端清单""删完刷新云端清单""下载期间不退出多选"）。

这违反 ADR 0023 的硬规则「禁止往 MainViewModel 加新方法」，且这些时序知识无法单测。

## 决策

新建 `feature/cloud/manager/CloudMediaOrchestrator.kt`，把该段编排整体搬入，依赖全部改为构造注入：

- 基础设施：`context`、`scope`、`mediaContentManager`、`selectionManager`、
  `mediaCloudDownloader`/`uploader`/`actions`（来自 `sync/media/`）。
- 宿主能力用 lambda（ADR 0023 铁律一）：`selectedAlbumsProvider`、`refreshMedia`、
  `loadAlbumData`、`notify`。
- 时序接缝（可测 + 显式表达不变量）：`attachRunner`、`cloudInventorySync`、
  `detachAlbumRunner`、`exitSelectionAfterDetach`。
- 不写 `init{}`（ADR 0023 铁律二）；本类无启动期自初始化需求。

`MainViewModel` 保留方法做转发；编排迁出时 UI 层 13 个调用点零改动。接入时，`AlbumsScreen` 通过
`loadCloudAccountsForAttach()` 现读账号并确定目标（见 ADR 0057）。`attachSelectedAlbumsToCloud(accountId: String? = null)`
经 `MainViewModel`、`CloudMediaOrchestrator` 和 `attachRunner` 把账号传给 `MediaCloudUploader.attachAlbums` 的
`preferredAccountId`；未传账号时仍按相册归属路由。装配在 `MainComponents`
中、位于 downloader/uploader/actions 之后（声明顺序即构造顺序，被依赖者在前）。

云意图状态 `cloudAlbumStateFlow` 随编排器迁出，`MainViewModel` 以 getter 转发。

## 备选方案

1. **只加注释、继续留在 ViewModel**：350 行继续增长，违反 ADR 0023，且时序不可测。
2. **把 `sync/media/` 下的能力也一并合并进编排器**：会复写已有实现（ADR 0031/0032 的
   downloader/actions/repository/inventory），不是本轮目标。编排器只做编排，不重写能力。
3. **迁出为独立模块 + 注入时序接缝（采纳）**：ViewModel 变薄，时序不变量可在纯测试中锁定。

## 后果

- `MainViewModel` 不再引用 `MsalAuthManager`/`GraphClientManager`/`MediaCloudRepository`/
  `CloudThumbCache`（`grep` 为空，A1 验收）。
- 新增 `CloudMediaOrchestratorTest`：接入完成后必刷库存、取消接入先删后退出选择、
  空选集只提示。变异目标 `cloud_orchestrator` 2/2 杀死。
- 云编排的时序知识从注释变成可断言的接缝（`cloudInventorySync`/`exitSelectionAfterDetach`）。
- ADR 0023 末尾补注：当前 MainViewModel 行数以本次实测为准（约 680 行，云编排段已迁出）。
