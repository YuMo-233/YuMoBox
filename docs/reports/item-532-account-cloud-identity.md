# Item 532 落地：账户与云盘的身份边界（调研 + 改动记录）

ADR：[0060-account-cloud-identity.md](../adr/0060-account-cloud-identity.md)（原 0055，因与主线 0055 云盘下载 ADR 撞号改号，内容不变）。
界面口径：[cloud-center-design-spec.md](../cloud-center-design-spec.md)。

## 一、改动前的现状（调研结论）

1. **配置同步绑哪个账号**：没有绑定概念。`SyncEngine.runSync(accountId)` 在 accountId 为空时走 `MsalAuthManager.acquireTokenSilentSuspend()`，即「MSAL 默认账号 = 最后一次登录的账号」；带 accountId 时按账号取令牌。`OneDriveSyncWorker` 更是对**每个** active 微软账号都跑一遍媒体同步 + `finishRun(accountId)`（配置同步），等于每个账号都同步配置。`CloudSyncForegroundTrigger` 同样逐账号 `SyncEngine.start(accountId)`。
2. **云盘账号怎么存**：`CloudStore`（`cloud_domain.db`）的 `cloud_accounts` 表，主键 `id`（`od_<hash>` / `ali_<hash>`），`UNIQUE(provider, provider_account_id)`，字段里有配额（`quota_bytes`/`used_bytes`）与 `status`（ACTIVE / NEEDS_REAUTH / REMOVED），**没有任何「主账号」字段**；`DB_VERSION = 1`、`onUpgrade` 为空。
3. **主账号字段是否存在**：不存在，账号之间没有任何优先级关系；`CloudAccountRouting` 只有 `defaultOneDriveAccountId`（按 sort_order/created_at 取第一个 active）与 `activeOneDriveAccountIds`。
4. **小号入口**：云盘中心的「添加 OneDrive 账号」直接调 `MsalAuthManager.signIn(activity)`（MSAL 交互式、支持多账号），登录成功后 `OneDriveAccountLinker.linkSignedIn` 落库成第二个 ACTIVE 行 —— 入口本身已经能用，缺的是「登录成功后刷新列表」（原代码登录后立刻 `refreshCloudAccounts()`，早于异步登录结果，等于没刷新）。
5. **按钮样式**：页面底部一个「添加账号」区，OneDrive 用实心 `Button`、阿里云盘用 `OutlinedButton`，两家样式不一致（斑马线）。
6. **容量**：只有逐账号配额，没有任何池化汇总；`CloudProviderGroup` 只做分组。
7. **账户与同步页**：`MicrosoftAuthSection` 用 `MsalAuthManager.getCurrentAccount`（MSAL 默认账号）展示与登出，文案没有「主账号」概念，与云盘中心重复。

## 二、改动

### 数据层（主账号持久化）

- `CloudAccount` 加 `isPrimary: Boolean = false`。
- `CloudStore`：`DB_VERSION` 1 → 2；`cloud_accounts` 加 `is_primary INTEGER NOT NULL DEFAULT 0`；partial unique index `ux_account_primary ON cloud_accounts(is_primary) WHERE is_primary = 1` —— 数据库层面保证**至多一个**主账号。
- `onUpgrade` v1→v2：加列 + 把最早的可用微软账号（ACTIVE 优先，再按 created_at/sort_order/id）补成主账号，保证历史库升级后配置同步仍有绑定点（一次性数据迁移，不是运行时兜底）。
- 新 API：`primaryAccount()`、`setPrimaryAccount(accountId)`（事务内校验存在、provider == ONEDRIVE、status != REMOVED，先清空再置一）；`updateAccountStatus(REMOVED)` 顺手清 `is_primary`，主账号登出即释放主账号位，**不自动提升**其它账号。
- `OneDriveAccountLinker`：只有「这次登录新建/认领出来的那一行」才可能在库里没有主账号时自动成为主账号（首次登录即主账号）；存量行不自动认领，避免主账号登出后 App 重启把别的旧账号悄悄提成主账号。

### 配置同步改绑

- `CloudAccountRouting.primaryOneDriveAccountId(context)`：主账号 id。
- `SyncEngine`：配置同步永远自己解析主账号（`start(force)` / 手动「立即同步」不带 accountId 时也一样），不再走「MSAL 默认账号」；没有主账号时进入 `Failed`（不可重试）并给出「请先在云盘中心设置主账号（配置同步只绑主账号）」，一个微软账号都没有时仍是「请先登录 Microsoft 账户」。令牌一律 `CloudTokenSource.accessTokenOrNull(主账号)`。
- `OneDriveSyncWorker`：媒体同步仍逐 active 账号跑；**配置同步只对主账号跑一次**（原来逐账号跑）。
- `CloudSyncForegroundTrigger`：媒体清单刷新逐账号；配置同步只触发一次且只在主账号可用时触发；无可用账号时不再用「旧档兜底」触发配置同步。

### 云盘中心界面

- 账号卡：主账号带实色「主账号」角标；非主账号的微软账号有「设为主账号」；阿里云盘账号没有该操作。
- 每个服务商分组内顶部一行容量池（`容量池 · 剩余 X · N 个账号`，未知时 `剩余空间未知`），池下面是逐账号明细；池不跨服务商求和。
- 添加账号按钮移进各自分组，两家统一实心按钮同尺寸（去掉描边样式），文案与 testTag 不变。
- 登录后刷新：`SettingsCloudCenterScreen` 收集 `MsalAuthManager.authResultFlow`，成功即刷新账号列表（修掉原来登录后立刻刷新、早于登录结果的时序问题）。
- `MainViewModel.cloudSetPrimaryAccount(accountId)`：置主账号 → 刷新列表 → 应用内提示「已设为主账号，配置同步改绑到该账号」。

### 账户与同步页

- `MicrosoftAuthSection` 文案明确为「Microsoft 主账号」：主账号承担配置同步（标签、标签组、回收站、水印等），其余微软账号在云盘中心「添加账号」；避免与云盘中心重复感。

### 文档

- ADR 0055 → 0060（主线已有 0055 云盘下载 ADR，本单只改自己这份的编号与标题，不动主线那份）。
- 新增 `docs/cloud-center-design-spec.md`（添加账号按钮样式不随云盘数量/服务商变化、角标语义、分池口径）。
- 新增调试地图 `docs/debug_md/cloud_identity_debug.md`。

## 三、与既有实现的差异（明确记录，未擅自改口径）

- 库里对相册落点有硬约束 `ux_landing_primary`（一本相册同时只有一条 PRIMARY 落点）。ADR D5/D6 的「落点可跨服务商自由选」按「同一时刻仍只有一条主落点，但可以选任一服务商」执行，没有放宽该索引。
- ADR 待定项「换主号时的配置迁移策略」按 ADR 0057 迁移机制处理，本单不新增迁移逻辑：改绑主账号后，配置同步从新主账号的 OneDrive 目录继续，旧主账号只是降为普通落点，不主动搬运云端旧数据。
