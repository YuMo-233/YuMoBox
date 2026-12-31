package com.example.yumoflatimagemanager.data

import android.util.Log
import com.example.yumoflatimagemanager.data.cloud.CloudFoundationMigrator
import com.example.yumoflatimagemanager.data.cloud.CloudIntentKeys
import com.example.yumoflatimagemanager.data.cloud.CloudMigrationMarker
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import com.example.yumoflatimagemanager.utils.AtomicFile
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * 配置管理类，负责统一管理所有配置文件
 * 使用Moshi进行JSON序列化和反序列化
 */
object ConfigManager {

    // 日志标签
    private const val TAG = "ConfigManager"

    // 配置文件目录
    private const val CONFIG_DIR_NAME = "config"

    // 配置文件名
    private const val FILE_NAME_SECURITY = "security.json"
    internal const val FILE_NAME_SHARED_PRIVACY = "cloud_album_privacy.json"
    private const val FILE_NAME_ALBUM = "album.json"
    private const val FILE_NAME_TAG = "tag.json"
    private const val FILE_NAME_WATERMARK = "watermark.json"
    private const val FILE_NAME_MIGRATION = "migration.json"
    private const val FILE_NAME_THEME = "theme.json"
    private const val FILE_NAME_SYNC_STATE = "sync_state.json"
    private const val FILE_NAME_MEDIA_SYNC_STATE = "media_sync_state.json"
    /** 旧扁平单份迁移成的哨兵分片键；首次拿到真实账号 id 时被认领。 */
    const val LEGACY_ACCOUNT_ID = "__legacy__"
    private const val FILE_NAME_MEDIA_SYNC_CONFIG = "media_sync.json"
    /** 一次性旧档迁移标记（ADR 0057）。 */
    private const val FILE_NAME_CLOUD_MIGRATION = "cloud_migration.json"

    private enum class LoadState {
        UNINITIALIZED,
        LOADED_FROM_DISK,
        DEFAULT_CREATED,
        FALLBACK_DUE_TO_READ_ERROR
    }

    // Moshi实例
    private val moshi: Moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    // ==================== 配置读写单元 ==================== //

    /**
     * 一份 JSON 配置的读写单元，收敛 security/album/tag/watermark/theme 五份配置的
     * "读 → 缓存 → LoadState → 防覆盖写"逻辑。
     *
     * 为什么单元化而不是继续逐份复制：这五份的逻辑逐字同构，复制的代价不是行数，而是语义漂移——
     * 例如 clearCache() 曾漏掉 theme，导致存储权限授予后主题缓存依旧是旧值。规则收敛到一处后，
     * 这类"漏改某一份"在结构上不再可能发生，防覆盖语义也只需在一处理解与验证。
     *
     * @param fileName 配置文件名（位于 YuMoBox/config/ 目录下）
     * @param clazz 反序列化目标类型
     * @param default 文件缺失或不可读时使用的默认值
     */
    private class ConfigUnit<T : Any>(
        private val fileName: String,
        private val clazz: Class<T>,
        private val default: () -> T
    ) {
        // 内存副本；null 表示尚未从磁盘加载
        private var cache: T? = null

        // 上次读取结果，决定 write 时是否需要防覆盖保护
        private var loadState = LoadState.UNINITIALIZED

        // 后台预热线程与主线程会并发进入 read/write：不加锁时两边可能各自从磁盘读一份、
        // 后完成者覆盖先完成者，或 write 读到半更新的 loadState 误判"读失败"而放弃写入。
        private val lock = Any()

        /**
         * 读取配置：首次调用从磁盘加载并缓存，之后直接返回内存副本。
         * 读取失败时返回默认值但不写盘——把"是否能覆盖磁盘"的决策留给 write。
         */
        fun read(): T = synchronized(lock) { readLocked() }

        /** 身份与权限不明时禁止把临时的空值用作新配置。 */
        fun readIfValid(): T? = synchronized(lock) {
            readLocked().takeUnless { loadState == LoadState.FALLBACK_DUE_TO_READ_ERROR }
        }

        private fun readLocked(): T {
            cache?.let { return it }

            val fromDisk = ConfigManager.readConfig(fileName, clazz)
            return if (fromDisk != null) {
                loadState = LoadState.LOADED_FROM_DISK
                fromDisk.also { cache = it }
            } else {
                // 区分两种情况：文件不存在＝全新安装，可以放心用默认值；
                // 文件存在却读不出＝读取失败，磁盘上可能仍有完好的用户数据
                loadState = if (ConfigManager.getConfigFile(fileName).exists()) {
                    LoadState.FALLBACK_DUE_TO_READ_ERROR
                } else {
                    LoadState.DEFAULT_CREATED
                }
                default().also { cache = it }
            }
        }

        /**
         * 写入配置。
         *
         * 防覆盖规则：若上次读取失败（磁盘有文件但读不出来），先重试读一次磁盘——
         * 读到就让调用方去拿最新数据、本次写入放弃（返回 false）；仍读不出且文件确实存在时
         * 才允许覆盖。目的是避免"读失败 → 拿默认值把磁盘上其实完好的用户配置覆盖掉"。
         */
        fun write(config: T): Boolean = synchronized(lock) { writeLocked(config) }

        private fun writeLocked(config: T): Boolean {
            if (loadState == LoadState.FALLBACK_DUE_TO_READ_ERROR) {
                val diskConfig = ConfigManager.readConfig(fileName, clazz)
                when {
                    diskConfig != null -> {
                        loadState = LoadState.LOADED_FROM_DISK
                        cache = diskConfig
                        return false // 磁盘数据可读，优先让调用方重新加载
                    }

                    ConfigManager.getConfigFile(fileName).exists() -> {
                        Log.w(TAG, "尝试覆盖写入 $fileName（之前读取失败）")
                        val result = ConfigManager.writeConfig(fileName, config)
                        if (result) {
                            cache = config
                            loadState = LoadState.LOADED_FROM_DISK
                        }
                        return result
                    }

                    else -> loadState = LoadState.DEFAULT_CREATED
                }
            }

            val result = ConfigManager.writeConfig(fileName, config)
            if (result) {
                cache = config
                loadState = LoadState.LOADED_FROM_DISK
            }
            return result
        }

        /** 丢弃内存副本，下次 read 重新走磁盘（用于存储权限变更后重新加载） */
        fun reset() {
            synchronized(lock) {
                cache = null
                loadState = LoadState.UNINITIALIZED
            }
        }
    }

    private val securityLock = Any()
    @Volatile private var checkedLegacyPrivacy = false
    private val securityUnit = ConfigUnit(FILE_NAME_SECURITY, DevicePrivacy::class.java) { DevicePrivacy() }
    private val albumUnit = ConfigUnit(FILE_NAME_ALBUM, AlbumConfig::class.java) { AlbumConfig() }
    private val tagUnit = ConfigUnit(FILE_NAME_TAG, TagConfig::class.java) { TagConfig() }
    private val watermarkUnit = ConfigUnit(FILE_NAME_WATERMARK, WatermarkConfig::class.java) { WatermarkConfig() }
    private val themeUnit = ConfigUnit(FILE_NAME_THEME, ThemeConfig::class.java) { ThemeConfig() }

    /**
     * 预热全部小型 JSON 配置（后台线程调用）。
     *
     * 为什么需要：`MainViewModel` 构造期在主线程同步读 theme.json，首次调用要付
     * 外部存储目录解析 + Moshi 适配器反射构建的成本，实测 371ms，直接表现为冷启动开屏多等一拍。
     * 在 Application.onCreate 里丢到后台线程先读一遍，主线程后来那次就只剩内存读取（实测 1ms）。
     *
     * 只预热这五份"启动期必然要用"的小配置；迁移/同步状态等大文件不在此列。
     *
     * 逐项 `runCatching`：目录解析在无存储权限时可能抛异常，而本方法跑在独立后台线程上，
     * 异常逃出去会杀掉整个进程。预热是纯优化，任何一项失败都应当什么都不发生。
     * 未授权时读到的是默认值，但授权后 `onStoragePermissionGranted` 会 `clearCache()` 重读。
     */
    fun prewarmAll() {
        runCatching { securityUnit.read() }
        runCatching { albumUnit.read() }
        runCatching { tagUnit.read() }
        runCatching { watermarkUnit.read() }
        runCatching { themeUnit.read() }
    }

    /**
     * 获取配置存储根目录
     * @return 配置存储根目录
     */
    fun getConfigRootDirectory(): File {
        return File(com.example.yumoflatimagemanager.utils.StoragePathCompat.getYuMoBoxDirectory(
            com.example.yumoflatimagemanager.AppApplication.appContext
        ), CONFIG_DIR_NAME)
    }

    /**
     * 创建配置目录
     * @return 是否创建成功
     */
    fun createConfigDirectory(): Boolean {
        val configDir = getConfigRootDirectory()
        if (!configDir.exists()) {
            return configDir.mkdirs()
        }
        return true
    }

    /**
     * 获取配置文件
     * @param fileName 配置文件名
     * @return 配置文件对象
     */
    fun getConfigFile(fileName: String): File {
        return File(getConfigRootDirectory(), fileName)
    }

    /**
     * 读取配置
     * @param fileName 配置文件名
     * @param clazz 配置类
     * @return 配置对象，如果文件不存在或读取失败则返回null
     */
    private fun <T : Any> readConfig(fileName: String, clazz: Class<T>): T? {
        val configFile = getConfigFile(fileName)
        if (!configFile.exists()) {
            return null
        }

        return try {
            val jsonString = FileInputStream(configFile).bufferedReader().use { it.readText() }
            val adapter: JsonAdapter<T> = moshi.adapter(clazz)
            adapter.fromJson(jsonString)
        } catch (e: IOException) {
            Log.e(TAG, "IO error reading config file $fileName: ${e.message}")
            null
        } catch (e: JsonDataException) {
            Log.e(TAG, "Malformed JSON in config file $fileName: ${e.message}")
            null
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error reading config file $fileName: ${e.message}")
            null
        }
    }

    /**
     * 写入配置
     * @param fileName 配置文件名
     * @param config 配置对象
     * @return 是否写入成功
     */
    private fun <T : Any> writeConfig(fileName: String, config: T): Boolean {
        val configFile = getConfigFile(fileName)
        return try {
            val adapter: JsonAdapter<T> = moshi.adapter(config::class.java as Class<T>)
            val jsonString = adapter.toJson(config)
            // 原子写：先写同目录 `.tmp` 再 rename 覆盖。
            // 为什么（真机教训）：进程被杀/写入中断时，直接截断写会留下半截 JSON，
            // 读取时解析失败 → 返回空 root → 云清单 + deltaLink + 接入进度**全部丢失**。
            // rename 在 Linux 上原子，最坏保留旧文件，不会出现"半个文件"。
            // 实现已抽到 AtomicFile，供标签/标签组/回收站/墓碑共用同一份语义。
            AtomicFile.writeText(configFile, jsonString)
        } catch (e: IOException) {
            Log.e(TAG, "IO error writing config file $fileName: ${e.message}")
            false
        } catch (e: JsonDataException) {
            Log.e(TAG, "JSON serialization error writing config file $fileName: ${e.message}")
            false
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error writing config file $fileName: ${e.message}")
            false
        }
    }

    // ==================== 安全模式配置 ==================== //

    /** 读失败时调用方只能保留原有可见性，不能以缺省的空名单批准公开。 */
    fun isSecurityConfigReadable(): Boolean = synchronized(securityLock) {
        securityUnit.readIfValid() != null
    }

    // 调用方会修改返回值，始终只给独立视图，不能直接修改缓存。
    fun readSecurityConfig(): SecurityConfig {
        upgradeLegacyCloudIds()
        return synchronized(securityLock) { securityUnit.read().policy().view() }
    }

    /** 旧混合文件只从本机读取。仅能在一个明确账号分片中找到的目录 ID 可以升级。 */
    private fun upgradeLegacyCloudIds(force: Boolean = false) {
        if (checkedLegacyPrivacy && !force) return
        val saved = securityUnit.readIfValid() ?: return
        val legacy = saved.privateAlbumIds.filter { it.startsWith("cloud_") && !it.startsWith("cloud_v2.") }
        if (legacy.isEmpty()) {
            checkedLegacyPrivacy = true
            return
        }
        // 在 securityLock 外读分片，避免和媒体更新的锁顺序相反。移除的账号也参与消歧。
        val shards = peekMediaSyncStateRoot().accounts
        val candidates = CloudAlbumBindings.all().groupBy { it.driveId }
        val replacements = legacy.mapNotNull { id ->
            val drive = id.removePrefix("cloud_").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val owner = shards.filterValues { it.albums[drive]?.cloudDriveId == drive }.keys.singleOrNull()
                ?: return@mapNotNull null
            if (owner == LEGACY_ACCOUNT_ID) return@mapNotNull null
            val binding = candidates[drive]?.singleOrNull() ?: return@mapNotNull null
            val key = CloudAlbumKey.parse(binding.cloudAlbumId) ?: return@mapNotNull null
            if (owner != shardKeyFor(key.provider, key.home) &&
                !(key.provider == CloudProvider.ONEDRIVE && owner == key.home)) return@mapNotNull null
            id to binding.cloudAlbumId
        }.toMap()
        synchronized(securityLock) {
            if (saved != securityUnit.readIfValid()) return
            if (replacements.isNotEmpty()) {
                val current = saved.policy()
                val view = current.view()
                val updated = view.copy(privateAlbumIds = view.privateAlbumIds.map { replacements[it] ?: it })
                if (!savePrivacy(current, current.edit(updated, System.currentTimeMillis()))) return
            }
            checkedLegacyPrivacy = true
        }
    }

    fun writeSecurityConfig(config: SecurityConfig): Boolean = synchronized(securityLock) {
        val current = securityUnit.readIfValid()?.policy() ?: return false
        val updated = current.edit(config, System.currentTimeMillis())
        savePrivacy(current, updated)
    }

    /** 与首次绑定及远端合并串行，避免读改写期间到达的私密标记被旧名单覆盖。 */
    fun updateSecurityConfig(change: (SecurityConfig) -> SecurityConfig): Boolean = synchronized(securityLock) {
        val current = securityUnit.readIfValid()?.policy() ?: return false
        val updated = current.edit(change(current.view()), System.currentTimeMillis())
        current == updated || savePrivacy(current, updated)
    }

    internal fun readAlbumBindings(): AlbumBindingState? = synchronized(securityLock) {
        securityUnit.readIfValid()?.bindings
    }

    internal fun updateAlbumBinding(cloudId: String, localId: String?): Boolean {
        if (localId != null) upgradeLegacyCloudIds(force = true)
        return synchronized(securityLock) {
            val current = securityUnit.readIfValid()?.policy() ?: return false
            // 旧名单在多个账号中都能命中时，不能凭首次下载把私密媒体公开。
            val driveId = CloudAlbumKey.parse(cloudId)?.driveId ?: return false
            if (localId != null && "cloud_$driveId" in current.local.privateAlbumIds) return false
            val updated = current.bind(cloudId, localId, System.currentTimeMillis()) ?: return false
            current == updated || savePrivacy(current, updated)
        }
    }

    /** 先落本机保护，目标仍是 STAGING 时查询会拒绝写入。切主失败回滚，不发布中间状态。 */
    internal fun transferAlbumBinding(
        source: String, target: String, now: Long, lockedAlbumId: String, switchLanding: () -> Boolean
    ): Boolean = synchronized(securityLock) {
        val current = securityUnit.readIfValid()?.policy() ?: return false
        if ((current.bindings.localIds[source] ?: source) != lockedAlbumId) return false
        val updated = current.transfer(source, target, now) ?: return false
        if (!securityUnit.write(updated.stored())) return false
        if (!runCatching { switchLanding() }.getOrDefault(false)) {
            if (!securityUnit.write(current.stored())) Log.e(TAG, "切主失败，恢复原绑定失败，需核对相册归属")
            return false
        }
        if (updated.shared != current.shared) writeConfig(FILE_NAME_SHARED_PRIVACY, updated.shared)
        true
    }

    private fun savePrivacy(current: AlbumPrivacy, next: AlbumPrivacy): Boolean {
        if (!securityUnit.write(next.stored())) return false
        // 本机文件为权威副本。导出失败不会撤销本地保护，下次配置同步前会重建。
        if (next.shared != current.shared) writeConfig(FILE_NAME_SHARED_PRIVACY, next.shared)
        return true
    }

    /** 只发布本机已确认的三元组。损坏、外来或含本机字段的副本不能直接上传。 */
    internal fun preparePrivacyExport(): Boolean = synchronized(securityLock) {
        val shared = securityUnit.readIfValid()?.shared ?: return false
        if (shared.marks.isEmpty() || !shared.valid()) return false
        val export = getConfigFile(FILE_NAME_SHARED_PRIVACY)
        val json = moshi.adapter(SharedAlbumPrivacy::class.java).toJson(shared)
        runCatching { export.isFile && export.readText() == json }.getOrDefault(false) ||
            AtomicFile.writeText(export, json)
    }

    internal fun privacyExportBytes(): ByteArray? = synchronized(securityLock) {
        val shared = securityUnit.readIfValid()?.shared ?: return null
        if (shared.marks.isEmpty() || !shared.valid()) return null
        moshi.adapter(SharedAlbumPrivacy::class.java).toJson(shared).toByteArray()
    }

    /** 返回合并后的本地快照。size = -1 表示两边各有更新，需要上传合并结果。 */
    internal fun mergeSharedPrivacy(download: File): LocalFile? = synchronized(securityLock) {
        val remote = runCatching {
            moshi.adapter(SharedAlbumPrivacy::class.java).failOnUnknown().fromJson(download.readText())
        }.getOrNull()?.takeIf { it.valid() } ?: return null
        val current = securityUnit.readIfValid()?.policy() ?: return null
        val next = current.merge(remote)
        if (next != current && !savePrivacy(current, next)) return null
        if (next.shared.marks.isNotEmpty() && !preparePrivacyExport()) return null
        val file = getConfigFile(FILE_NAME_SHARED_PRIVACY)
        LocalFile(if (next.shared != remote) -1L else file.length(), file.lastModified())
    }

    private fun SharedAlbumPrivacy.valid() = marks.all { (id, mark) ->
        CloudAlbumKey.parse(id) != null && mark.changedAt in 1 until Long.MAX_VALUE
    }

    // ==================== 相册配置 ==================== //

    /**
     * 读取相册配置
     * @return 相册配置
     */
    fun readAlbumConfig(): AlbumConfig = albumUnit.read()

    /**
     * 写入相册配置
     * @param config 相册配置
     * @return 是否写入成功
     */
    fun writeAlbumConfig(config: AlbumConfig): Boolean = synchronized(albumUnit) { albumUnit.write(config) }

    /** local_ 编码含绝对目录。仅剔除这部分本机身份，保留云端相册和其他已有设置。 */
    private fun AlbumConfig.withDeviceSettings(device: AlbumConfig): AlbumConfig {
        fun local(id: String) = id.startsWith("local_")
        fun <T> merge(remote: Map<String, T>, current: Map<String, T>) =
            (remote.filterKeys { !local(it) } + current.filterKeys { local(it) }).toMutableMap()
        val positions = merge(gridScrollPositions, device.gridScrollPositions)
        positions.replaceAll { key, position ->
            if (!local(key) && position.albumId?.let(::local) == true) position.copy(albumId = null) else position
        }
        device.gridScrollPositions.forEach { (key, position) ->
            if (position.albumId?.let(::local) == true) positions[key] = position
        }
        return copy(
            gridColumns = merge(gridColumns, device.gridColumns),
            sortConfigs = merge(sortConfigs, device.sortConfigs),
            gridScrollPositions = positions,
            groupedAlbumChildIds = (groupedAlbumChildIds.filterNot(::local) +
                device.groupedAlbumChildIds.filter(::local)).toMutableList(),
            tagCoverUris = merge(tagCoverUris, device.tagCoverUris)
        )
    }

    internal fun albumExportBytes(): ByteArray? = synchronized(albumUnit) {
        val current = readConfig(FILE_NAME_ALBUM, AlbumConfig::class.java) ?: return null
        moshi.adapter(AlbumConfig::class.java).toJson(current.withDeviceSettings(AlbumConfig())).toByteArray()
    }

    internal fun importAlbumSettings(download: File, mtime: Long): LocalFile? = synchronized(albumUnit) {
        val incoming = runCatching {
            moshi.adapter(AlbumConfig::class.java).fromJson(download.readText())
        }.getOrNull() ?: return null
        val current = albumUnit.readIfValid() ?: return null
        if (!albumUnit.write(incoming.withDeviceSettings(current))) return null
        val file = getConfigFile(FILE_NAME_ALBUM)
        if (mtime > 0) file.setLastModified(mtime)
        LocalFile(file.length(), file.lastModified())
    }

    // ==================== 标签配置 ==================== //

    /**
     * 读取标签配置
     * @return 标签配置
     */
    fun readTagConfig(): TagConfig = tagUnit.read()

    /**
     * 写入标签配置
     * @param config 标签配置
     * @return 是否写入成功
     */
    fun writeTagConfig(config: TagConfig): Boolean = tagUnit.write(config)

    // ==================== 水印配置 ==================== //

    /**
     * 读取水印配置
     * @return 水印配置
     */
    fun readWatermarkConfig(): WatermarkConfig = watermarkUnit.read()

    /**
     * 写入水印配置
     * @param config 水印配置
     * @return 是否写入成功
     */
    fun writeWatermarkConfig(config: WatermarkConfig): Boolean = watermarkUnit.write(config)

    // ==================== 迁移配置 ==================== //

    /**
     * 读取迁移配置
     * @return 迁移配置
     */
    fun readMigrationConfig(): MigrationConfig {
        return readConfig(FILE_NAME_MIGRATION, MigrationConfig::class.java)
            ?: MigrationConfig()
    }

    /**
     * 写入迁移配置
     * @param config 迁移配置
     * @return 是否写入成功
     */
    fun writeMigrationConfig(config: MigrationConfig): Boolean {
        return writeConfig(FILE_NAME_MIGRATION, config)
    }

    /**
     * 读取双向同步的基线状态。直接读盘不缓存（同步过程会频繁更新，需与磁盘即时一致）。
     * `sync_state.json` 不在 UploadTargets 的 config 白名单内，永不上传。
     */
    fun readSyncState(): SyncStateFile {
        return readConfig(FILE_NAME_SYNC_STATE, SyncStateFile::class.java)
            ?: SyncStateFile()
    }

    /**
     * 写入双向同步的基线状态。
     * @return 是否写入成功
     */
    fun writeSyncState(state: SyncStateFile): Boolean {
        return writeConfig(FILE_NAME_SYNC_STATE, state)
    }

    /**
     * 读取云媒体同步缓存（当前账号那一片）。直接读盘不缓存。
     * `media_sync_state.json` 不在 config 白名单内，永不上传（含每设备独立的意图标记）。
     *
     * **按账号分片**（审查 P0-9）：文件外层是 [MediaSyncStateRoot]，本方法只取当前登录账号
     * （`homeAccountId`）那一片；未登录回退到最后活动账号的那片（离线优先，仍是"某个账号"的，
     * 绝不会把 A 的相册显示给 B）。
     *
     * 兼容旧单份文件：旧文件是扁平 `{albums,...}`，由 [readMediaSyncStateRoot] 自动迁移。
     */
    fun readMediaSyncState(accountId: String? = null): MediaSyncStateFile {
        synchronized(mediaSyncStateLock) {
            val root = readMediaSyncStateRoot()
            // 显式按账号（cloud_accounts.id）读它那一片；null 走旧的「默认账号」口径。
            if (accountId != null) return readShard(root, accountId)
            val realId = com.example.yumoflatimagemanager.auth.MsalAuthManager.defaultAccountIdSync()
            val realKey = realId?.takeIf { it.isNotBlank() }?.let { shardKeyFor(CloudProvider.ONEDRIVE, it) }
            // 认领 legacy 片：首次拿到真实账号 id 且该账号还没有自己的片 → 把旧单份数据迁给它。
            if (realKey != null && realId != null &&
                !root.accounts.containsKey(realKey) && !root.accounts.containsKey(realId) &&
                root.accounts.containsKey(LEGACY_ACCOUNT_ID)) {
                val adopted = root.accounts.remove(LEGACY_ACCOUNT_ID) ?: MediaSyncStateFile()
                root.accounts[realKey] = adopted
                root.currentAccountId = realKey
                runCatching { writeConfig(FILE_NAME_MEDIA_SYNC_STATE, root) }
                Log.i(TAG, "媒体同步状态认领：legacy 片 → 账号 $realKey")
                return adopted
            }
            // 分片 key 规范形式 <provider>:<providerAccountId>；旧裸 accountId 只读兼容。
            val rawId = realId ?: rawAccountIdOf(root.currentAccountId)
            if (rawId != null) {
                root.accounts[shardKeyFor(CloudProvider.ONEDRIVE, rawId)]?.let { return it }
                root.accounts[rawId]?.let { return it }
                return MediaSyncStateFile()
            }
            // 未登录且只有 legacy 哨兵片（旧单份离线可见）：读哨兵片
            return root.accounts[LEGACY_ACCOUNT_ID] ?: MediaSyncStateFile()
        }
    }

    /** 写入当前账号那一片（未登录且有最后活动账号时写回该账号，否则放弃写入）。 */
    fun writeMediaSyncState(state: MediaSyncStateFile, accountId: String? = null): Boolean {
        synchronized(mediaSyncStateLock) {
            val root = readMediaSyncStateRoot()
            if (accountId != null) {
                val account = CloudAlbumBindings.account(accountId) ?: return false
                val home = account.providerAccountId
                val provider = account.provider
                val key = shardKeyFor(provider, home)
                if (provider == CloudProvider.ONEDRIVE) root.accounts.remove(home)
                CloudIntentKeys.scopeLocalState(state, provider, home)
                root.accounts[key] = state
                return writeConfig(FILE_NAME_MEDIA_SYNC_STATE, root)
            }
            val realId = com.example.yumoflatimagemanager.auth.MsalAuthManager.defaultAccountIdSync()
            val rawId = realId ?: rawAccountIdOf(root.currentAccountId)
            val key = if (rawId == null) {
                if (root.currentAccountId != LEGACY_ACCOUNT_ID) return false
                LEGACY_ACCOUNT_ID
            } else shardKeyFor(CloudProvider.ONEDRIVE, rawId)
            // 旧裸 key 迁成新 key（不留旧键）
            if (rawId != null && key != rawId) root.accounts.remove(rawId)
            root.accounts[key] = state
            root.currentAccountId = key
            return writeConfig(FILE_NAME_MEDIA_SYNC_STATE, root)
        }
    }

    /** 媒体同步状态的进程内锁：所有"读整份 → 改字段 → 写整份"必须串行，否则互相覆盖丢数据。 */
    private val mediaSyncStateLock = Any()

    /** 分片 key 规范形式：<provider>:<providerAccountId>（ADR 0057）。 */
    private fun shardKeyFor(provider: CloudProvider, providerAccountId: String): String =
        provider.wire + ":" + providerAccountId

    /** 显式按账号读分片（不认领 legacy、不改写文件）：账号无云端身份 → 空片。 */
    private fun readShard(root: MediaSyncStateRoot, accountId: String): MediaSyncStateFile {
        val account = CloudAlbumBindings.account(accountId) ?: return MediaSyncStateFile()
        val home = account.providerAccountId
        val provider = account.provider
        val shard = root.accounts[shardKeyFor(provider, home)]
            ?: root.accounts[home]?.takeIf { provider == CloudProvider.ONEDRIVE }
            ?: MediaSyncStateFile()
        CloudIntentKeys.scopeLocalState(shard, provider, home)
        return shard
    }

    /** 从分片 key 还原裸 accountId（新 key 去前缀，旧裸 key 原样；哨兵/空返回 null）。 */
    private fun rawAccountIdOf(key: String?): String? {
        if (key.isNullOrBlank() || key == LEGACY_ACCOUNT_ID) return null
        val sep = key.indexOf(':')
        if (sep > 0 && key.substring(0, sep) != CloudProvider.ONEDRIVE.wire) return null
        return if (sep > 0) key.substring(sep + 1) else key
    }

    /**
     * **字段级事务**更新当前账号的媒体同步状态。
     *
     * 为什么需要（真机教训）：上传器（长事务，持有一份旧快照）、云端清单刷新、落点登记、
     * 改名跟随都会"读整份→写整份"。若各自拿旧快照写回，后写者会抹掉先写者刚改的字段
     * （典型：接入进度被清单刷新覆盖 → 重启后又被当"已接入成功"）。
     * 这里在锁内**重新读盘**最新分片，只让 [block] 改它负责的字段，再整份写回。
     *
     * @return 是否写入成功
     */
    fun updateMediaSyncState(accountId: String? = null, block: (MediaSyncStateFile) -> Unit): Boolean {
        synchronized(mediaSyncStateLock) {
            val root = readMediaSyncStateRoot()
            // 显式按账号更新它那一片（后台任务/相册动作链路带 accountId，不读全局默认账号）。
            if (accountId != null) {
                val account = CloudAlbumBindings.account(accountId) ?: return false
                val home = account.providerAccountId
                val provider = account.provider
                val key = shardKeyFor(provider, home)
                if (provider == CloudProvider.ONEDRIVE && root.accounts.containsKey(home)) {
                    val old = root.accounts.remove(home)
                    if (!root.accounts.containsKey(key) && old != null) root.accounts[key] = old
                }
                val shard = root.accounts.getOrPut(key) { MediaSyncStateFile() }
                CloudIntentKeys.scopeLocalState(shard, provider, home)
                block(shard)
                root.currentAccountId = key
                val ok = writeConfig(FILE_NAME_MEDIA_SYNC_STATE, root)
                Log.i(TAG, "updateMediaSyncState: id=$key pending=${shard.pendingAttach.keys} write=$ok")
                return ok
            }
            // 认领 legacy 片（与 readMediaSyncState 同策略），拿到当前账号分片
            val realId = com.example.yumoflatimagemanager.auth.MsalAuthManager.defaultAccountIdSync()
            val realKey = realId?.takeIf { it.isNotBlank() }?.let { shardKeyFor(CloudProvider.ONEDRIVE, it) }
            if (realKey != null && realId != null &&
                !root.accounts.containsKey(realKey) && !root.accounts.containsKey(realId) &&
                root.accounts.containsKey(LEGACY_ACCOUNT_ID)
            ) {
                root.accounts[realKey] = root.accounts.remove(LEGACY_ACCOUNT_ID) ?: MediaSyncStateFile()
                root.currentAccountId = realKey
            }
            val rawId = realId ?: rawAccountIdOf(root.currentAccountId)
            val id = if (rawId == null) {
                if (root.currentAccountId != LEGACY_ACCOUNT_ID) {
                    Log.w(TAG, "updateMediaSyncState: 无账号 id，放弃写入")
                    return false
                }
                LEGACY_ACCOUNT_ID
            } else shardKeyFor(CloudProvider.ONEDRIVE, rawId)
            // 旧裸 key 迁成新 key：旧片搬过去（新 key 已有数据则以新 key 为准）
            if (rawId != null && id != rawId && root.accounts.containsKey(rawId)) {
                val old = root.accounts.remove(rawId)
                if (!root.accounts.containsKey(id) && old != null) root.accounts[id] = old
            }
            val shard = root.accounts.getOrPut(id) { MediaSyncStateFile() }
            block(shard)
            root.currentAccountId = id
            val ok = writeConfig(FILE_NAME_MEDIA_SYNC_STATE, root)
            Log.i(TAG, "updateMediaSyncState: id=$id pending=${shard.pendingAttach.keys} write=$ok")
            return ok
        }
    }

    // ==================== 接入进度（pendingAttach）便捷读写 ==================== //

    /** 读当前账号未完成的接入进度（相册名 → 进度）。只读，不写入。 */
    fun readPendingAttach(accountId: String? = null): Map<String, PendingAttach> =
        readMediaSyncState(accountId).pendingAttach.toMap()

    /** 标记某相册开始/继续接入（phase=UPLOADING）。 */
    fun markAttachUploading(
        albumName: String,
        total: Int,
        done: Int = 0,
        accountId: String? = null
    ): Boolean =
        updateMediaSyncState(accountId) { st ->
            st.pendingAttach[albumName] = PendingAttach(
                phase = PendingAttach.PHASE_UPLOADING,
                total = total,
                done = done,
                updatedAt = System.currentTimeMillis()
            )
        }

    /** 更新某相册接入进度（已处理张数）。 */
    fun updateAttachProgress(albumName: String, done: Int, accountId: String? = null): Boolean =
        updateMediaSyncState(accountId) { st ->
            val cur = st.pendingAttach[albumName] ?: PendingAttach(
                phase = PendingAttach.PHASE_UPLOADING, total = done, done = 0
            )
            st.pendingAttach[albumName] = cur.copy(
                phase = PendingAttach.PHASE_UPLOADING,
                done = done,
                updatedAt = System.currentTimeMillis()
            )
        }

    /** 把某相册的接入标成暂停（取消/中断）：保留 done/total 供 UI 显示"继续接入 X/Y"。 */
    fun pauseAttach(albumName: String, done: Int? = null, accountId: String? = null): Boolean =
        updateMediaSyncState(accountId) { st ->
            val cur = st.pendingAttach[albumName] ?: return@updateMediaSyncState
            st.pendingAttach[albumName] = cur.copy(
                phase = PendingAttach.PHASE_PAUSED,
                done = done ?: cur.done,
                updatedAt = System.currentTimeMillis()
            )
        }

    /** 某相册接入已完成：从 pending 移除（不再显示"继续接入"）。 */
    fun clearAttach(albumName: String, accountId: String? = null): Boolean =
        updateMediaSyncState(accountId) { st -> st.pendingAttach.remove(albumName) }

    /**
     * 启动归一化：把遗留的 UPLOADING 一律改判为 PAUSED。
     * 进程被杀时无法保证收尾代码执行，只要 phase 还停在 UPLOADING 就说明"上次没跑完"，
     * 按用户决策等同于"取消"——不自动续传，等用户点"继续接入"。
     */
    fun normalizeStaleAttachPhases(accountId: String? = null): Boolean = updateMediaSyncState(accountId) { st ->
        var changed = false
        st.pendingAttach.replaceAll { _, p ->
            if (p.phase == PendingAttach.PHASE_UPLOADING) {
                changed = true
                p.copy(phase = PendingAttach.PHASE_PAUSED, updatedAt = System.currentTimeMillis())
            } else p
        }
        if (!changed) { /* 仍需返回，写回等价内容无害 */ }
    }

    // ==================== 多云盘地基迁移（ADR 0057） ==================== //

    /** 仅供 CloudFoundationMigrator 使用：读整份分片根（不做 legacy 认领/改写）。 */
    fun readMediaSyncStateRootForCloudMigration(): MediaSyncStateRoot =
        synchronized(mediaSyncStateLock) { readMediaSyncStateRoot() }

    /** 绑定查询只看已明确归属的分片，不认领、迁移或写入旧档。 */
    internal fun peekMediaSyncStateRoot(): MediaSyncStateRoot = synchronized(mediaSyncStateLock) {
        readConfig(FILE_NAME_MEDIA_SYNC_STATE, MediaSyncStateRoot::class.java) ?: MediaSyncStateRoot()
    }

    /** 仅供 CloudFoundationMigrator 使用：写整份分片根。 */
    fun writeMediaSyncStateRootForCloudMigration(root: MediaSyncStateRoot): Boolean =
        synchronized(mediaSyncStateLock) { writeConfig(FILE_NAME_MEDIA_SYNC_STATE, root) }

    /** 切主时在同一把锁内只变更对应分片，避免覆盖其他正在下载的相册。 */
    internal fun moveMediaSyncCache(change: (MediaSyncStateRoot) -> Boolean): Boolean = synchronized(mediaSyncStateLock) {
        val root = readMediaSyncStateRoot()
        !change(root) || writeConfig(FILE_NAME_MEDIA_SYNC_STATE, root)
    }

    /** 一次性旧档迁移标记（cloud_migration.json）。 */
    fun readCloudMigrationMarker(): CloudMigrationMarker =
        readConfig(FILE_NAME_CLOUD_MIGRATION, CloudMigrationMarker::class.java) ?: CloudMigrationMarker()

    fun isCloudFoundationMigrated(): Boolean =
        readCloudMigrationMarker().version >= CloudFoundationMigrator.MARKER_VERSION

    fun markCloudFoundationMigrated(at: Long = System.currentTimeMillis()): Boolean =
        writeConfig(
            FILE_NAME_CLOUD_MIGRATION,
            CloudMigrationMarker(version = CloudFoundationMigrator.MARKER_VERSION, completedAt = at)
        )

    /** 读外层（分片根）。旧扁平文件自动迁移为 legacy 分片（见下）。 */
    private fun readMediaSyncStateRoot(): MediaSyncStateRoot {
        val configFile = getConfigFile(FILE_NAME_MEDIA_SYNC_STATE)
        if (!configFile.exists()) return MediaSyncStateRoot()
        return try {
            val json = FileInputStream(configFile).bufferedReader().use { it.readText() }
            val rootAdapter = moshi.adapter(MediaSyncStateRoot::class.java)
            // 旧扁平文件没有 `accounts` 键、但有 `albums` 键 → 判为 legacy，按单份解析并迁移成一片。
            if (json.contains("\"accounts\"")) {
                rootAdapter.fromJson(json) ?: MediaSyncStateRoot()
            } else if (json.contains("\"albums\"")) {
                val legacy = moshi.adapter(MediaSyncStateFile::class.java).fromJson(json)
                    ?: MediaSyncStateFile()
                migrateLegacy(legacy, configFile)
            } else {
                rootAdapter.fromJson(json) ?: MediaSyncStateRoot()
            }
        } catch (e: Exception) {
            Log.e(TAG, "读取媒体同步分片失败: ${e.message}")
            MediaSyncStateRoot()
        }
    }

    /**
     * 把旧扁平单份迁移成 legacy 分片：先落到哨兵 [LEGACY_ACCOUNT_ID]，
     * 等首次拿到真实账号 id 时再由 [readMediaSyncState] 回退/认领（见 A4 迁移策略）。
     * 返回迁移后的 root（同时落盘）。
     */
    private fun migrateLegacy(legacy: MediaSyncStateFile, configFile: File): MediaSyncStateRoot {
        val root = MediaSyncStateRoot(
            currentAccountId = LEGACY_ACCOUNT_ID,
            accounts = mutableMapOf(LEGACY_ACCOUNT_ID to legacy)
        )
        runCatching { writeConfig(FILE_NAME_MEDIA_SYNC_STATE, root) }
        Log.i(TAG, "媒体同步状态迁移：旧单份 → legacy 分片")
        return root
    }

    /** 读取云媒体同步开关配置。 */
    fun readCloudMediaSyncConfig(): CloudMediaSyncConfig {
        return readConfig(FILE_NAME_MEDIA_SYNC_CONFIG, CloudMediaSyncConfig::class.java)
            ?: CloudMediaSyncConfig()
    }

    /** 写入云媒体同步开关配置。 */
    fun writeCloudMediaSyncConfig(config: CloudMediaSyncConfig): Boolean {
        return writeConfig(FILE_NAME_MEDIA_SYNC_CONFIG, config)
    }

    /**
     * 检查配置是否已迁移
     * @return 是否已迁移
     */
    fun isConfigMigrated(): Boolean {
        return readMigrationConfig().isConfigMigrated
    }

    /**
     * 标记配置已迁移
     * @return 是否标记成功
     */
    fun markConfigMigrated(): Boolean {
        return writeMigrationConfig(MigrationConfig(true))
    }

    /**
     * 清除所有配置的内存缓存，下次读取重新走磁盘。
     * 权限变更后必须调用，否则会用旧的（可能是默认值的）内存副本写回磁盘。
     */
    fun clearCache() {
        synchronized(securityLock) {
            securityUnit.reset()
            checkedLegacyPrivacy = false
        }
        albumUnit.reset()
        tagUnit.reset()
        watermarkUnit.reset()
        themeUnit.reset()
    }

    /**
     * 删除所有配置文件
     * @return 是否删除成功
     */
    fun deleteAllConfigFiles(): Boolean {
        val configDir = getConfigRootDirectory()
        if (!configDir.exists()) {
            return true
        }

        val files = configDir.listFiles()
        if (files.isNullOrEmpty()) {
            return true
        }

        var allDeleted = true
        for (file in files) {
            if (!file.delete()) {
                allDeleted = false
            }
        }

        if (allDeleted) {
            clearCache()
        }

        return allDeleted
    }

    // ==================== 主题配置 ==================== //

    /**
     * 读取主题配置
     * @return 主题配置
     */
    fun readThemeConfig(): ThemeConfig = themeUnit.read()

    /**
     * 写入主题配置
     * @param config 主题配置
     * @return 是否写入成功
     */
    fun writeThemeConfig(config: ThemeConfig): Boolean = themeUnit.write(config)
}
