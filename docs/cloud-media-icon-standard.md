# 云媒体状态与图标标准（对齐 OneDrive Files On-Demand）

> 用途：YuMoBox 阶段二"同步盘"的**状态模型与图标口径**单一事实源。
> 来源：微软官方文档（见每节 URL）+ 本项目移植时的取舍。
> 标注规则：**【官方】** = 微软文档明文；**【实测】** = 本项目探针/真机实测；**【推断】** = 无官方明文，按机制合理推得。
> 维护：本文件只收"代码之外的流程级信息"；`CloudState` 等代码常量以源码为准，此处只做口径映射。

---

## 1. 三态骨架（最硬的事实）

OneDrive 桌面端的文件状态本质是 **3 态 + 传输态**，不是连续量：

| 状态 | 官方名称 | 图标（桌面/资源管理器） | 本地有无文件 | 占空间 | 断网可读 |
|---|---|---|---|---|---|
| **仅联机** | Online-only | **蓝色云朵轮廓** | 无（仅占位） | ~0（1KB 头） | **否** |
| **本地可用** | Locally available | **白圈 + 绿色勾** | 有（已水合） | 有 | **是** |
| **始终保留** | Always keep on this device（pinned） | **绿色实心圆 + 白色勾** | 有 | 有 | **是** |

**【官方】** 状态由客户端属性表达，迁移规则就是这对命令：
| 动作 | 命令 | 状态迁移 |
|---|---|---|
| 始终保留在此设备 | `attrib +p` | Online-only → **Pinned**（触发下载） |
| 释放空间 | `attrib +u` | Locally available/Pinned → **Online-only**（清本地内容） |
| （无直接"本地可用"命令） | `attrib -p` | Pinned → **Locally available**（clearpin） |

> 原文："To set an online-only file or folder to 'locally available,' you must first set it to 'always available.'"
> 即到"本地可用"必须 **pinned → clearpin**，印证状态是离散三态。
> 来源：https://learn.microsoft.com/en-us/sharepoint/files-on-demand-windows

### 传输态 / 异常态（叠加在三态之上）

| 状态 | 官方名称 | 图标 | 含义 |
|---|---|---|---|
| 正在同步 | Syncing | 云 + 同步箭头 | 上传或云→本机下载进行中 |
| 同步错误 | Sync error | **红圈 + 白十字**（通知区） | 无法同步该文件/文件夹 |
| 已暂停同步 | Paused | 云 + 暂停符号 | 文件当前未同步 |
| 被管理员阻止 | Blocked | 灰圆 + 横条 | 工作/学校账户策略限制 |
| 已共享 | Shared | 蓝云轮廓 + 人物图标 | 该文件/文件夹已共享 |
| 新文件 | New | 三条蓝色短线 | 新出现的文件 |

**【官方】** 来源：https://support.microsoft.com/en-us/office/what-do-the-onedrive-icons-mean-11143026-8000-44f8-aaa9-67c985aa49b3 (中文: https://support.microsoft.com/zh-cn/office/onedrive-图标的含义-11143026-8000-44f8-aaa9-67c985aa49b3)

---

## 2. 文件夹的"混合态"

**【官方】微软支持页只字未提**"文件夹里部分本地、部分在云端时显示什么图标"，也无优先级规则。
官方唯一明确的文件夹图标是"带链节的文件夹"= 共享文件夹快捷方式。

**【推断】** 实测经验（非文档）：取消固定后文件夹显示**蓝云轮廓**，固定后显示**绿勾**；不存在官方定义的"半填充"图标。

> **本项目自定规则（因官方无定义）**：文件夹状态**按子项聚合**——
> 全本地 → 绿勾；全云端 → 蓝云；部分本地部分云端 → **蓝云 + 角标**（混合，见 §4 映射）。

---

## 3. 占位文件的文件系统语义

**【官方】** 占位文件（placeholder）用 **reparse point** 实现，且会被 CfAPI 对普通应用**隐藏**（同步引擎与 `%systemroot%` 下进程例外）。占位仅占 **1 KB** 文件系统头；逻辑大小仍是真实字节数。三态由 CfAPI 表达：
- `CF_PLACEHOLDER_STATE_PARTIAL`（内容未就绪）
- `CF_PLACEHOLDER_STATE_PARTIALLY_ON_DISK`（仅部分存在于本地）
- `CF_PLACEHOLDER_STATE_IN_SYNC`（与云同步）

断网打开 online-only 文件**打不开**，联网打开即触发水合（hydration）。
来源：https://learn.microsoft.com/en-us/windows/win32/cfapi/build-a-cloud-file-sync-engine 、
https://learn.microsoft.com/en-us/windows/win32/api/cfapi/ne-cfapi-cf_placeholder_state 、
https://support.microsoft.com/en-us/office/save-disk-space-with-onedrive-files-on-demand-for-windows-0e6860d3-d9f3-4971-b321-7092438fb38e

> **本项目落法**：安卓侧没有 CfAPI，**不建占位文件**。云图 `ImageItem.uri` 用合成协议
> `yumocloud://<remoteId>`（源码 `CloudUri`），本机无文件，"不占空间"天然成立；"是否本地有文件"
> 由 `CloudState` 表达（见 §4）。下载（水合）后才落真实文件、变本地态。

---

## 4. 本项目映射（YuMoBox 阶段二）

数据模型三态（源码 `data/CloudState.kt`），对应 OneDrive 语义：

| 本项目 `CloudState` | 含义 | 对应 OneDrive | 本机无文件？ |
|---|---|---|---|
| `LOCAL` | 纯本地，未上云 | （未纳入同步范围） | 否 |
| `BACKED_UP` | 本地有、云端也有 | Locally available / Pinned | 否 |
| `CLOUD_ONLY` | 纯云端，本机无文件（`uri` 为 `yumocloud://`） | Online-only | 是 |

相册级意图标记（源码 `MediaCloudActions`，存 `media_sync_state.json`，**每设备独立、绝不上传**）：
`RELEASED`（= 已释放空间，对应 OneDrive unpinned/online-only 意图）、`PINNED`（= 固定到本机，对应 always-keep）。

**图标口径（本项目采用）**
| 场景 | 图标 |
|---|---|
| 纯云相册 / 纯云图（未下载） | 蓝色云朵轮廓 |
| 纯本地相册 | （不画，或绿色勾） |
| 本地 + 云端都有（需标识时） | 云 + 勾 |
| 已固定到本机 | 绿色实心圆 + 白勾（或等价"固定"标记） |

> **实现现状（已落地）**：`ui/components/CloudStatusBadge.kt` 定义 `MediaCloudBadge` 六态
> （CLOUD_ONLY / LOCAL_AVAILABLE / PINNED / SYNCING / ERROR / MIXED）与统一角标组件。
> `AlbumCard` 封面右上画相册级角标（与"私"角标错位），`SimplifiedImageCard` 加可选 `cloudBadge`
> 参数在右下画图级角标。状态源：`MainViewModel.cloudAlbumStateFlow`（可观察的 PINNED/RELEASED）。
> 判定口径以源码 `CloudStatusBadge` 为准（本节为目标口径）。

---

## 5. 时间戳（保序相关，与图标无关但同属状态标准）

**【官方】** `driveItem` 存两套时间：服务端时间（`driveItem.createdDateTime`/`lastModifiedDateTime`）与**客户端原始时间**
（`fileSystemInfo.createdDateTime`/`lastModifiedDateTime`，read/write，documented 举例正是"本地创建早于上传"）。
拍摄时间可经 `photo.takenDateTime` 拿到（**消费版**才返回全量；Business/SharePoint 只返回 takenDateTime）。
**Video facet 无拍摄时间字段**。来源：https://learn.microsoft.com/en-us/graph/api/resources/filesysteminfo 、
https://learn.microsoft.com/en-us/graph/api/resources/photo 、https://learn.microsoft.com/en-us/graph/api/resources/video

**【实测·本项目】** `fileSystemInfo.createdDateTime` 可 PATCH 写入、`$select` 读回**完全一致**（探针 `CloudSyncProbeActivity`）。
本项目即把本地 `captureTime` 写进该字段做保序（详见 ADR 0031 决策 3）。

---

## 6. 移动端（安卓/iOS OneDrive App）行为

**【官方】移动端文档对照片查看 UX 着墨极少**，以下逐条标确定性：
1. **网格缩略图**：显示**真缩略图**（靠 thumbnails 接口，服务器端生成，无需下载原图）。【推断】
2. **全屏查看器**：是否"先低清后原图"**官方无说明**。【不确定】
3. **捏合/双击放大是否分级缩略图**：**官方完全未记载**。【不确定】→ 本项目的"两档缩略图"是**自研**，非抄移动端。
4. **触发下载的操作**（确定）：打开阅读、Save/存到设备、标记离线。
5. **离线保留动作**：Android = **Keep offline**，iOS = **Make Available Offline**；三点菜单选；单文件与文件夹都支持（文件夹离线需 M365 Premium）；撤销 = **Online only** / Remove from Offline；释放 = Files available offline 关 toggle 或 "Clean up space"。
6. **本地 vs 仅云端区分图标**：移动端官方未描述专用云角标【不确定】；桌面端三态图标见 §1。
来源：https://support.microsoft.com/en-us/onedrive/how-to-download-onedrive-files-to-your-mobile 、
https://support.microsoft.com/en-us/onedrive/read-files-or-folders-offline-in-onedrive-for-android 、
https://support.microsoft.com/en-us/onedrive/clean-up-space-on-your-android-device-with-onedrive

---

## 7. 附：状态机小结表（速查）

| 状态名 | 图标 | 本地有文件 | 占空间 | 断网可读 | 可执行动作 |
|---|---|---|---|---|---|
| 仅联机 Online-only | 蓝云轮廓 | 否 | ~0 | 否 | 保留(→下载)、释放(无效)、打开(联网水合) |
| 本地可用 Locally available | 白圈+绿勾 | 是 | 是 | 是 | 释放(→仅联机)、保留(→固定) |
| 始终保留 Pinned | 绿实心圆+白勾 | 是 | 是 | 是 | 释放(→仅联机)、取消固定(→本地可用) |
| 正在同步 Syncing | 云+同步箭头 | 传输中 | 变化 | 视内容 | 通常不可操作 |
| 同步错误 Error | 红圈+白十字 | 不定 | 不定 | 不定 | 重试 |
| 已暂停 Paused | 云+暂停符号 | 保持 | 保持 | 已有内容可读 | 恢复同步 |
| 已共享 Shared | 蓝云+人物 | 同基础态 | 同基础态 | 同基础态 | 管理访问 |
| 被阻止 Blocked | 灰圆+横条 | 否 | 否 | 否 | 无 |

## 8. 移植三条硬结论

1. **pin/固定是纯客户端概念**，Graph 读写皆无对应字段（`driveItem` 无 pin 字段，已核 v1.0 + beta）→ 必须自建本地表并自己实现"释放/保留"。
   来源：https://learn.microsoft.com/en-us/graph/api/resources/driveitem?view=graph-rest-1.0
2. **状态本质是 3 态 + 传输态**，别设计成连续状态机。
3. **文件夹混合态官方无定义** → 自己按子项聚合；**排序基准时间自存并由下载后写回保证**，不赌系统行为。
