## Item 407 阶段 A：同服务商跨账号整本相册迁移核心

只做状态机 + 存储 + 测试，不涉及界面。

### 新增文件
- `app/src/main/java/com/example/yumoflatimagemanager/data/cloud/migration/AlbumMigrationModels.kt`
- `app/src/main/java/com/example/yumoflatimagemanager/data/cloud/migration/AlbumMigrationStore.kt`
- `app/src/main/java/com/example/yumoflatimagemanager/data/cloud/migration/AlbumOwnershipSwitcher.kt`
- `app/src/main/java/com/example/yumoflatimagemanager/data/cloud/migration/AlbumMigrationEngine.kt`
- `app/src/test/java/com/example/yumoflatimagemanager/data/cloud/migration/AlbumMigrationEngineTest.kt`

### 改动既有文件（仅尾部追加）
- `data/cloud/CloudStore.kt`：追加 `updateMigration`、`deleteLanding`、`switchAlbumPrimary`（单事务切主）
- `scripts/mutation_test.py`：追加 `cloud_album_migration`、`cloud_album_migration_rules` 两个变异目标（5+2 条）

### 行为要点
- 仅同服务商跨账号（ADR 0057 D7）：跨服务商 / 同账号 / 空账号 / 账号未接入都 `Rejected`，**不建 album_migrations 行**。
- 状态机 `COPYING → VERIFYING → SWITCHING → CLEANING → DONE`；任一步失败进 `FAILED` + 原因，失败时所在阶段写进 `manifest_json.failedState`，`recover` 从该阶段续跑（COPYING 跳过已传成功的文件，不重复上传）。
- D11：删源只在 `cleanStep`（CLEANING）发生，且 `cleanStep` 入口再校验 state==CLEANING；VERIFYING 数量/大小不通过、SWITCHING 失败都不删源。
- 切主改的数据：`album_landings` 源落点 role→REPLICA、state→PENDING_DELETE（部分唯一索引不允许两条 PRIMARY）；目标落点 role→PRIMARY、state→ACTIVE；`logical_albums.provider/owner_account_id`→目标账号；已登记 `cloud_images` 按清单把源账号 remoteId 改指目标账号新 remoteId + 目标落点；媒体同步状态分片缓存从源账号挪到目标账号。全部在一个事务里，失败整体回滚返回 false。
- CLEANING 全部删成功后删源落点行、状态置 DONE；删源失败（非 NotFound）记 FAILED 可由 `recover` 只重跑 CLEANING。
- 不改数据库 schema：迁移附加字段（albumName/provider/sourceAccountId/sourceLandingId/sourceRemoteDirId/targetLandingId/targetRemoteDirId/failedState/逐图 items）都在 `manifest_json` payload 里。

### 测试覆盖（7 个用例）
1. 正常全流程：目标 3 张逐字节一致、删源事件晚于切主事件、状态 DONE、copied/verified=3、主落点归目标
2. 校验时目标少一张 → FAILED/VERIFYING，源仍在，无切主无删源
3. 校验时大小不一致 → FAILED/VERIFYING，源仍在，无切主无删源
4. 切主失败 → FAILED/SWITCHING，源仍在，无删源
5. 删源失败 → FAILED/CLEANING，恢复后 DONE，不重走切主
6. 跨服务商 + 同账号 → Rejected 且 0 迁移行、目标无写入、无切主无删源
7. COPYING 中途失败 → 已成功 2 张不重复上传，恢复后 DONE

### 验证
- 本机无 JVM，不跑 gradle；编译/单测/lint/变异由云端 CI 出读数（见 checks）。
- mutation 目标预期全杀：数量校验失效、大小校验失效、切主失败被吞、删源失败被吞、续跑重复上传、跨服务商不拒绝、同账号不拒绝。