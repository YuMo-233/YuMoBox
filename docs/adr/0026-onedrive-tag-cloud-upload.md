# 0026 — 标签云端镜像：手动单向上传到 OneDrive

> **已被 ADR 0027 扩展为多目标**：上传范围从"只有标签"扩大到全部用户设置（标签组/回收站/水印/核心配置）。本文其余决定继续有效。

## Context

标签档案是本地 `YuMoBox/tags/tag_{id}.json`（每标签一份，ADR 0025 已把其内部身份结构收口为单一身份卡）。项目早已有 MSAL 登录（`Files.ReadWrite.All` scope）与 Graph 只读能力（配额/头像），但**没有任何文件读写**；`OneDriveSyncWorker` 是空壳且从未被调度。

目标是用最小路径验证"标签能不能安全上到云端、并证明它到了"，为后续图片同步与双向同步打底。

现状约束：

- `microsoft-graph:5.74.0` 是零调用占位依赖（ADR 0005），它依赖 JVM 版 msal4j，与项目用的 MSAL Android 是两套不兼容的认证。
- 标签文件很小（最大 153KB，174 个共 1.9MB），远低于 Graph 简单上传 4MB 上限。
- 本地存有大量历史标签，用户不能因为一次上传失败而丢掉进度。

## Decision

### 1. 云端目录布局固定

`YuMoBox/` 下 `tags/`。根目录与子目录名在代码里是常量，不做用户配置——多一层配置就多一层"云端与本地对不上"的可能。

### 2. 手写 OkHttp，不引入 Graph SDK

在现有 `GraphClientManager` 上扩展，与已用的 MSAL Android 天然兼容，不增 APK 体积。新增 `ensureFolder` / `uploadSmallFile` / `listChildren`，共享一个 OkHttpClient，响应走 Moshi codegen（ADR 0009 一致）。既有三个只读方法本次不动。

### 3. 手动 + 单向 + 只传标签本体

设置页一个按钮触发，本地覆盖云端。不上传图片、分组、回收站、config，不做下载。原因：双向同步需要冲突策略与 lastSync 基线，那是独立的一刀，不该混进"能不能传上去"的验证里。

### 4. 逐文件上传 + 重试 + 断点续传

- 每批 20 个，批间 200ms；每批开始刷新一次 token。
- 单文件最多重试 3 次（仅 429/5xx/网络），退避 500/1000/2000ms；401 重取一次 token 再试；其余 4xx 立即记失败并继续。
- 连续 5 次网络失败熔断，保留已完成进度。
- 断点续传靠 `YuMoBox/config/tag_cloud_sync.json` 记录每个文件的 `size + lastModified` 指纹；重跑时指纹未变即跳过。不依赖 eTag：本地没有云端基线，比 eTag 更直接。
- 每批结束写一次进度（9 次落盘，而非 174 次）。

### 5. 列回自检

上传完列云端 `YuMoBox/tags/`（跟随 `@odata.nextLink` 分页），与本地文件名+大小比对，报告缺失/多余/大小不符。**只报告不删除**——首版不引入删除语义，避免误删用户云端文件。

## Considered Options

- **用 Microsoft Graph SDK**：拒绝。与 MSAL Android 是两套认证，接入要额外搭桥，且体积大（ADR 0005 已把它标为零调用占位）。
- **upload session（分片）**：拒绝。标签文件全部 <4MB，简单 PUT 足够；分片带来状态机复杂度而无收益。
- **自动/定时同步**：拒绝。没有双向与冲突策略前，自动上传只会让"云端被本地旧数据反复覆盖"成为默认行为。
- **依赖 eTag 判重**：拒绝。本地无云端基线，`size+lastModified` 已能覆盖"文件是否变化"。
- **双向（含下载）**：推迟。下载会覆盖本地，需先设计冲突与备份，不属于最小验证。

## Consequences

- 云端 `YuMoBox/tags/` 是**镜像不是主存储**：本地始终权威，本刀不处理"云端更新了但本地没变"的方向。
- 新增 `config/tag_cloud_sync.json` 作为同步进度档案（非用户数据、可随时删除，删了只是重传一遍）。
- 上传状态放在 `TagCloudUploader` 的 object StateFlow，不进 ViewModel 也不进页面 remember：上传长于页面停留，页面级协程会被取消，与断点续传矛盾。
- 后续要接图片同步时，`GraphClientManager` 的文件 API 与 `TagCloudUploader` 的分批/重试骨架可直接复用；图片需补 upload session（>4MB）。
- MSAL 冷启动竞态由 `awaitClient()` 超时兜底解决（5s），超时按"请先登录"提示，不抛异常。
