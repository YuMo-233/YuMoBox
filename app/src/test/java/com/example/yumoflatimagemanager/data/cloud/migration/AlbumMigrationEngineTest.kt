package com.example.yumoflatimagemanager.data.cloud.migration

import com.example.yumoflatimagemanager.data.cloud.AlbumLanding
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.sync.media.CloudDriveAccountInfo
import com.example.yumoflatimagemanager.sync.media.CloudDriveAlbumTree
import com.example.yumoflatimagemanager.sync.media.CloudDriveCapabilities
import com.example.yumoflatimagemanager.sync.media.CloudDriveClient
import com.example.yumoflatimagemanager.sync.media.CloudDriveError
import com.example.yumoflatimagemanager.sync.media.CloudDriveItem
import com.example.yumoflatimagemanager.sync.media.CloudDrivePage
import com.example.yumoflatimagemanager.sync.media.CloudDriveQuota
import com.example.yumoflatimagemanager.sync.media.CloudDriveResult
import com.example.yumoflatimagemanager.sync.media.CloudDriveTextFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Item 407 阶段 A：同服务商跨账号整本相册迁移状态机。
 *
 * 覆盖：全流程（且断言删源在切主之后）、校验不一致/切主失败/删源失败都不丢源、
 * 跨服务商与同账号拒绝不建行、COPYING 断点续跑不重复上传。
 */
@RunWith(RobolectricTestRunner::class)
class AlbumMigrationEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val root = "YuMoBox"
    private val album = "旅行"
    private lateinit var workDir: File

    @Before
    fun setUp() {
        workDir = tempFolder.newFolder("migration_work")
    }

    private fun albumPath(): String = "$root/album/$album"

    private fun newHarness(): Harness = Harness(root, album, workDir)

    @Test
    fun `正常全流程_三张图复制校验切主删源后完成且删源发生在切主之后`() = runBlocking {
        val h = newHarness()
        val a = byteArrayOf(1, 2, 3)
        val b = byteArrayOf(4, 5)
        val c = byteArrayOf(6, 7, 8, 9)
        h.seedSourceAlbum(mapOf("a.jpg" to a, "b.jpg" to b, "c.jpg" to c))

        val outcome = h.engine().start("src", "dst", album)

        assertTrue("应完成：$outcome", outcome is MigrationOutcome.Completed)
        val targetFiles = h.target.filesIn(albumPath())
        assertEquals(setOf("a.jpg", "b.jpg", "c.jpg"), targetFiles.keys)
        assertTrue("a.jpg 内容应与源一致", a.contentEquals(targetFiles.getValue("a.jpg")))
        assertTrue("b.jpg 内容应与源一致", b.contentEquals(targetFiles.getValue("b.jpg")))
        assertTrue("c.jpg 内容应与源一致", c.contentEquals(targetFiles.getValue("c.jpg")))
        val switchIndex = h.events.indexOf("switch")
        val firstDeleteIndex = h.events.indexOfFirst { it.startsWith("delete:") }
        assertTrue("应发生过切主：${h.events}", switchIndex >= 0)
        assertTrue("应发生过删源：${h.events}", firstDeleteIndex >= 0)
        assertTrue("删源必须发生在切主之后：${h.events}", firstDeleteIndex > switchIndex)
        assertTrue("源云端文件应已删空", h.source.filesIn(albumPath()).isEmpty())
        assertEquals(1, h.switchRequests.size)
        assertEquals("cloud_1", h.switchRequests.single().albumId)
        val record = h.store.migrations().single()
        assertEquals(MigrationState.DONE, record.migration.state)
        assertEquals(3, record.migration.totalCount)
        assertEquals(3, record.migration.copiedCount)
        assertEquals(3, record.migration.verifiedCount)
        assertNull(record.migration.error)
        // 切主后：主落点在目标账号、源落点已收尾删行
        val primaries = h.store.landings.values.filter { it.role == "PRIMARY" }
        assertEquals(1, primaries.size)
        assertEquals("dst", primaries.single().accountId)
        assertNull(h.store.landings["ld_src"])
    }

    @Test
    fun `目标同名同大小但没有本次上传回执时不切主不删源`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(mapOf("a.jpg" to byteArrayOf(1)))
        h.target.addFile("${albumPath()}/a.jpg", byteArrayOf(2))
        assertTrue(h.engine().start("src", "dst", album) is MigrationOutcome.Failed)
        assertTrue(h.switchRequests.isEmpty())
        assertTrue(h.events.none { it.startsWith("delete:") })
        assertTrue(h.source.filesIn(albumPath()).getValue("a.jpg").contentEquals(byteArrayOf(1)))
        assertTrue(h.target.filesIn(albumPath()).getValue("a.jpg").contentEquals(byteArrayOf(2)))
    }

    @Test
    fun `切主失败后同大小目标文件被替换重试仍不删源`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(mapOf("a.jpg" to byteArrayOf(1)))
        h.switchSucceeds = false
        assertTrue(h.engine().start("src", "dst", album) is MigrationOutcome.Failed)
        h.target.addFile("${albumPath()}/a.jpg", byteArrayOf(2))
        h.switchSucceeds = true
        assertTrue(h.engine().recover(h.store.migrations().single().migration.id) is MigrationOutcome.Failed)
        assertEquals(1, h.switchRequests.size)
        assertTrue(h.events.none { it.startsWith("delete:") })
    }

    @Test
    fun `校验时目标少一张失败且源文件仍在`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(
            mapOf("a.jpg" to byteArrayOf(1), "b.jpg" to byteArrayOf(2), "c.jpg" to byteArrayOf(3))
        )
        h.target.skipUploadNames = mutableSetOf("b.jpg")

        val outcome = h.engine().start("src", "dst", album)

        assertTrue("应失败：$outcome", outcome is MigrationOutcome.Failed)
        assertTrue("校验不过不得切主", h.switchRequests.isEmpty())
        assertTrue("校验不过不得删源：${h.events}", h.events.none { it.startsWith("delete:") })
        assertEquals(setOf("a.jpg", "b.jpg", "c.jpg"), h.source.filesIn(albumPath()).keys)
        val record = h.store.migrations().single()
        assertEquals(MigrationState.FAILED, record.migration.state)
        assertEquals(MigrationState.VERIFYING, record.manifest.failedState)
        assertTrue("原因应写明数量不一致", record.migration.error.orEmpty().contains("数量不一致"))
    }

    @Test
    fun `校验时目标大小不一致失败且源文件仍在`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(
            mapOf("a.jpg" to byteArrayOf(1), "b.jpg" to byteArrayOf(2, 3), "c.jpg" to byteArrayOf(4))
        )
        // 上传后落盘被截断 → 数量一致但 b.jpg 大小不一致
        h.target.truncateUploadNames = mutableSetOf("b.jpg")

        val outcome = h.engine().start("src", "dst", album)

        assertTrue("应失败：$outcome", outcome is MigrationOutcome.Failed)
        assertTrue("校验不过不得切主", h.switchRequests.isEmpty())
        assertTrue("校验不过不得删源：${h.events}", h.events.none { it.startsWith("delete:") })
        assertEquals(3, h.source.filesIn(albumPath()).size)
        val record = h.store.migrations().single()
        assertEquals(MigrationState.FAILED, record.migration.state)
        assertEquals(MigrationState.VERIFYING, record.manifest.failedState)
        assertTrue("原因应写明大小不一致", record.migration.error.orEmpty().contains("大小不一致"))
    }

    @Test
    fun `切主失败进失败态且源文件仍在`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(
            mapOf("a.jpg" to byteArrayOf(1), "b.jpg" to byteArrayOf(2), "c.jpg" to byteArrayOf(3))
        )
        h.switchSucceeds = false

        val outcome = h.engine().start("src", "dst", album)

        assertTrue("应失败：$outcome", outcome is MigrationOutcome.Failed)
        assertEquals(1, h.switchRequests.size)
        assertTrue("切主失败绝不允许删源：${h.events}", h.events.none { it.startsWith("delete:") })
        assertEquals(3, h.source.filesIn(albumPath()).size)
        assertEquals(3, h.target.filesIn(albumPath()).size)
        val record = h.store.migrations().single()
        assertEquals(MigrationState.FAILED, record.migration.state)
        assertEquals(MigrationState.SWITCHING, record.manifest.failedState)
    }

    @Test fun `清理重试时目标已换成同名同大小文件则保留源`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(mapOf("a.jpg" to byteArrayOf(1)))
        h.source.failDeleteNames.add("a.jpg")
        assertTrue(h.engine().start("src", "dst", album) is MigrationOutcome.Failed)
        h.source.failDeleteNames.clear()
        h.target.addFile("${albumPath()}/a.jpg", byteArrayOf(2))
        assertTrue(h.engine().recover(h.store.migrations().single().migration.id) is MigrationOutcome.Failed)
        assertTrue(h.events.none { it.startsWith("delete:") })
        assertTrue(h.source.filesIn(albumPath()).getValue("a.jpg").contentEquals(byteArrayOf(1)))
    }

    @Test fun `清理请求发出时源版本变化不能删掉新内容`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(mapOf("a.jpg" to byteArrayOf(1)))
        h.source.changeBeforeDelete = true
        assertTrue(h.engine().start("src", "dst", album) is MigrationOutcome.Failed)
        assertTrue(h.events.none { it.startsWith("delete:") })
        assertTrue(h.source.filesIn(albumPath()).getValue("a.jpg").contentEquals(byteArrayOf(9)))
        assertTrue(h.target.filesIn(albumPath()).getValue("a.jpg").contentEquals(byteArrayOf(1)))
    }

    @Test fun `迁移目录包含文档时不复制也不删源`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(mapOf("a.jpg" to byteArrayOf(1), "note.txt" to byteArrayOf(2)))
        assertTrue(h.engine().start("src", "dst", album) is MigrationOutcome.Failed)
        assertTrue(h.events.isEmpty())
        assertEquals(2, h.source.filesIn(albumPath()).size)
    }

    @Test
    fun `删源失败进失败态可恢复且恢复后完成`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(
            mapOf("a.jpg" to byteArrayOf(1), "b.jpg" to byteArrayOf(2), "c.jpg" to byteArrayOf(3))
        )
        h.source.failDeleteNames = mutableSetOf("b.jpg")

        val first = h.engine().start("src", "dst", album)

        assertTrue("删源失败应进失败态：$first", first is MigrationOutcome.Failed)
        val failed = h.store.migrations().single()
        assertEquals(MigrationState.FAILED, failed.migration.state)
        assertEquals(MigrationState.CLEANING, failed.manifest.failedState)
        assertTrue("源应部分还在（b.jpg）", "b.jpg" in h.source.filesIn(albumPath()).keys)
        assertEquals(1, h.switchRequests.size)

        h.source.failDeleteNames.clear()
        val recovered = h.engine().recover(failed.migration.id)

        assertTrue("恢复后应完成：$recovered", recovered is MigrationOutcome.Completed)
        assertTrue("源云端文件应已删空", h.source.filesIn(albumPath()).isEmpty())
        assertEquals("恢复不得重走切主", 1, h.switchRequests.size)
        assertEquals(MigrationState.DONE, h.store.migrations().single().migration.state)
    }

    @Test
    fun `跨服务商与同账号都被拒绝且不建行`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(mapOf("a.jpg" to byteArrayOf(1)))

        val cross = h.engine().start("src", "ali", album)
        assertTrue("跨服务商应被拒：$cross", cross is MigrationOutcome.Rejected)
        assertTrue(
            "拒绝原因应说明只支持同服务商",
            (cross as MigrationOutcome.Rejected).reason.contains("同服务商")
        )

        val same = h.engine().start("src", "src", album)
        assertTrue("同账号应被拒：$same", same is MigrationOutcome.Rejected)
        assertTrue(
            "拒绝原因应说明同账号",
            (same as MigrationOutcome.Rejected).reason.contains("相同")
        )

        assertTrue("被拒时不得建迁移行", h.store.migrations().isEmpty())
        assertEquals(0, h.store.insertCount)
        assertEquals(1, h.source.filesIn(albumPath()).size)
        assertTrue("目标账号不应被写入任何文件", h.target.filesIn(albumPath()).isEmpty())
        assertTrue("被拒时不得切主或删源", h.switchRequests.isEmpty() && h.events.none { it.startsWith("delete:") })
    }

    @Test
    fun `复制中途失败后恢复不重复上传已成功的文件`() = runBlocking {
        val h = newHarness()
        h.seedSourceAlbum(
            mapOf("a.jpg" to byteArrayOf(1), "b.jpg" to byteArrayOf(2), "c.jpg" to byteArrayOf(3))
        )
        h.target.failUploadNames = mutableSetOf("c.jpg")

        val first = h.engine().start("src", "dst", album)

        assertTrue("复制中途失败应进失败态：$first", first is MigrationOutcome.Failed)
        val failed = h.store.migrations().single()
        assertEquals(MigrationState.FAILED, failed.migration.state)
        assertEquals(MigrationState.COPYING, failed.manifest.failedState)
        assertEquals(2, failed.migration.copiedCount)
        assertEquals(2, h.target.filesIn(albumPath()).size)
        assertEquals(listOf("a.jpg", "b.jpg"), h.target.uploadedNames.toList())
        assertTrue("失败时不得切主或删源", h.switchRequests.isEmpty() && h.events.none { it.startsWith("delete:") })

        h.target.failUploadNames.clear()
        val recovered = h.engine().recover(failed.migration.id)

        assertTrue("恢复后应完成：$recovered", recovered is MigrationOutcome.Completed)
        assertEquals("a.jpg 不应重复上传", 1, h.target.uploadedNames.count { it == "a.jpg" })
        assertEquals("b.jpg 不应重复上传", 1, h.target.uploadedNames.count { it == "b.jpg" })
        assertEquals("c.jpg 应补传一次", 1, h.target.uploadedNames.count { it == "c.jpg" })
        assertEquals(3, h.target.filesIn(albumPath()).size)
        assertTrue("源云端文件应已删空", h.source.filesIn(albumPath()).isEmpty())
        assertEquals(MigrationState.DONE, h.store.migrations().single().migration.state)
    }

    // ==================== 测试替身 ==================== //

    private class Harness(val root: String, val albumName: String, val workDir: File) {
        val events = mutableListOf<String>()
        val source = FakeDrive(CloudProvider.ONEDRIVE, events)
        val target = FakeDrive(CloudProvider.ONEDRIVE, events)
        val store = FakeMigrationStore()
        val switchRequests = mutableListOf<AlbumSwitchRequest>()
        var switchSucceeds = true
        private var now = 1_000L

        private val providers = mapOf(
            "src" to CloudProvider.ONEDRIVE,
            "dst" to CloudProvider.ONEDRIVE,
            "od_other" to CloudProvider.ONEDRIVE,
            "ali" to CloudProvider.ALIYUN
        )

        private val accounts = mapOf(
            "src" to CloudAccount(id = "src", provider = CloudProvider.ONEDRIVE, providerAccountId = "home_src"),
            "dst" to CloudAccount(id = "dst", provider = CloudProvider.ONEDRIVE, providerAccountId = "home_dst"),
            "od_other" to CloudAccount(id = "od_other", provider = CloudProvider.ONEDRIVE, providerAccountId = "home_other"),
            "ali" to CloudAccount(id = "ali", provider = CloudProvider.ALIYUN, providerAccountId = "ali_web")
        )

        private val switcher = AlbumOwnershipSwitcher { request ->
            switchRequests.add(request)
            events.add("switch")
            if (!switchSucceeds) {
                AlbumSwitchResult(false, "模拟切主事务失败")
            } else {
                store.landings[request.sourceLandingId]?.let {
                    store.landings[request.sourceLandingId] = it.copy(role = "REPLICA", state = "PENDING_DELETE")
                }
                store.landings[request.targetLandingId]?.let {
                    store.landings[request.targetLandingId] = it.copy(role = "PRIMARY", state = "ACTIVE")
                }
                AlbumSwitchResult(true)
            }
        }

        fun engine(): AlbumMigrationEngine = AlbumMigrationEngine(
            clientFor = { accountId -> if (accountId == "src") source else target },
            store = store,
            switcher = switcher,
            clock = {
                now += 1
                now
            },
            workDir = workDir,
            providerOf = { id -> providers[id] },
            accountOf = { id -> accounts[id] },
            rootName = root,
            newLandingId = { albumId, accountId, remoteDirId -> "ld_${albumId}_${accountId}_$remoteDirId" }
        )

        fun seedSourceAlbum(files: Map<String, ByteArray>) {
            val dir = "$root/album/$albumName"
            source.ensureFolderNode(dir)
            for ((name, bytes) in files) source.addFile("$dir/$name", bytes)
            val dirId = source.folderId(dir)
            store.landings["ld_src"] = AlbumLanding(
                id = "ld_src",
                albumId = "cloud_1",
                accountId = "src",
                provider = "ONEDRIVE",
                remoteDirId = dirId,
                remoteName = albumName,
                role = "PRIMARY",
                state = "ACTIVE"
            )
        }
    }

    private class FakeMigrationStore : AlbumMigrationStore {
        val records = linkedMapOf<String, AlbumMigrationRecord>()
        val landings = linkedMapOf<String, AlbumLanding>()
        var insertCount = 0

        override fun insertMigration(record: AlbumMigrationRecord): Boolean {
            insertCount += 1
            records[record.migration.id] = record
            return true
        }

        override fun updateMigration(record: AlbumMigrationRecord) {
            records[record.migration.id] = record
        }

        override fun migration(id: String): AlbumMigrationRecord? = records[id]

        override fun migrations(): List<AlbumMigrationRecord> = records.values.toList()

        override fun landingForAccountRemote(accountId: String, remoteDirId: String): AlbumLanding? =
            landings.values.firstOrNull { it.accountId == accountId && it.remoteDirId == remoteDirId }

        override fun insertLanding(landing: AlbumLanding) {
            landings[landing.id] = landing
        }

        override fun deleteLanding(landingId: String) {
            landings.remove(landingId)
        }
    }

    /** 内存云盘：路径 → 节点（文件夹/文件字节），承载 list/ensure/upload/download/delete。 */
    private class FakeDrive(
        override val provider: CloudProvider,
        private val events: MutableList<String>
    ) : CloudDriveClient {

        private class Node(
            val id: String,
            val path: String,
            val name: String,
            val isFolder: Boolean,
            val bytes: ByteArray = ByteArray(0)
        )

        private val nodes = LinkedHashMap<String, Node>()
        private var seq = 0
        val uploadedNames = mutableListOf<String>()
        var skipUploadNames: MutableSet<String> = mutableSetOf()
        var failUploadNames: MutableSet<String> = mutableSetOf()
        var truncateUploadNames: MutableSet<String> = mutableSetOf()
        var failDeleteNames: MutableSet<String> = mutableSetOf()

        override val capabilities = CloudDriveCapabilities(
            supportsDeltaSync = false,
            supportsContentHash = false,
            supportsVideoPreview = false,
            supportsPermanentDelete = false,
            supportsThumbnail = false,
            supportsFileTimePatch = false
        )

        private fun join(parent: String, name: String): String =
            if (parent.isEmpty()) name else "$parent/$name"

        private fun parentOf(path: String): String =
            if (path.contains('/')) path.substringBeforeLast('/') else ""

        private fun nameOf(path: String): String = path.substringAfterLast('/')

        fun ensureFolderNode(path: String) {
            if (path.isEmpty()) return
            ensureFolderNode(parentOf(path))
            if (nodes[path] == null) {
                nodes[path] = Node("n${++seq}", path, nameOf(path), true)
            }
        }

        fun addFile(path: String, bytes: ByteArray) {
            ensureFolderNode(parentOf(path))
            nodes[path] = Node("n${++seq}", path, nameOf(path), false, bytes)
        }

        fun folderId(path: String): String = nodes[path]?.id ?: error("没有这个目录：$path")

        fun filesIn(folderPath: String): Map<String, ByteArray> = nodes.values
            .filter { !it.isFolder && parentOf(it.path) == folderPath }
            .associate { it.name to it.bytes }

        private fun info(node: Node) = CloudDriveItem(
            id = node.id, name = node.name, isFolder = node.isFolder, sizeBytes = node.bytes.size.toLong(),
            eTag = "${node.id}-${node.bytes.contentHashCode()}", parentId = nodes[parentOf(node.path)]?.id,
            mimeType = if (node.name.endsWith(".jpg")) "image/jpeg" else "text/plain"
        )

        override suspend fun itemById(fileId: String): CloudDriveResult<CloudDriveItem> {
            val node = nodes.values.singleOrNull { it.id == fileId }
                ?: return CloudDriveResult.Err(CloudDriveError.NotFound("文件不存在"))
            return CloudDriveResult.Ok(info(node))
        }

        override suspend fun uploadIntoFolder(folderId: String, name: String, source: File): CloudDriveResult<CloudDriveItem> {
            val folder = nodes.values.single { it.isFolder && it.id == folderId }
            val path = join(folder.path, name)
            if (path in nodes) return CloudDriveResult.Err(CloudDriveError.Conflict("已有同名文件"))
            return uploadFile(path, source.readBytes(), null, null)
        }

        var changeBeforeDelete = false
        override suspend fun deleteVersion(fileId: String, eTag: String): CloudDriveResult<Unit> {
            val node = nodes.values.single { it.id == fileId }
            if (changeBeforeDelete) node.bytes[0] = 9
            if (info(node).eTag != eTag) return CloudDriveResult.Err(CloudDriveError.Conflict("版本已变化"))
            return delete(fileId, false)
        }

        override suspend fun listChildren(
            folderPath: String,
            cursor: String?,
            limit: Int
        ): CloudDriveResult<CloudDrivePage> = CloudDriveResult.Ok(
            CloudDrivePage(
                nodes.values.filter { parentOf(it.path) == folderPath }.map(::info)
            )
        )

        override suspend fun listAlbumTree(
            rootName: String,
            deltaCursor: String?
        ): CloudDriveResult<CloudDriveAlbumTree> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun downloadFile(fileId: String, sink: File): CloudDriveResult<Unit> {
            val node = nodes.values.firstOrNull { it.id == fileId && !it.isFolder }
                ?: return CloudDriveResult.Err(CloudDriveError.NotFound("没有这个文件：$fileId"))
            sink.parentFile?.mkdirs()
            sink.writeBytes(node.bytes)
            return CloudDriveResult.Ok(Unit)
        }

        override suspend fun readTextFile(remotePath: String): CloudDriveResult<CloudDriveTextFile?> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun downloadThumbnail(
            fileId: String,
            size: String,
            sink: File
        ): CloudDriveResult<Unit> = CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun getDownloadUrl(fileId: String): CloudDriveResult<String> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun ensureFolder(parentPath: String, name: String): CloudDriveResult<Unit> {
            ensureFolderNode(join(parentPath, name))
            return CloudDriveResult.Ok(Unit)
        }

        override suspend fun uploadFile(
            remotePath: String,
            bytes: ByteArray,
            mimeType: String?,
            ifMatch: String?
        ): CloudDriveResult<CloudDriveItem> {
            val name = nameOf(remotePath)
            if (name in failUploadNames) {
                return CloudDriveResult.Err(CloudDriveError.Network("模拟上传失败：$name"))
            }
            uploadedNames.add(name)
            events.add("upload:$name")
            ensureFolderNode(parentOf(remotePath))
            if (name in skipUploadNames) {
                // 假装成功但没落盘 → 目标缺这张
                return CloudDriveResult.Ok(
                    CloudDriveItem(id = "skip:$name", name = name, isFolder = false, sizeBytes = bytes.size.toLong())
                )
            }
            val stored = if (name in truncateUploadNames && bytes.isNotEmpty()) byteArrayOf(bytes[0]) else bytes
            val node = Node("n${++seq}", remotePath, name, false, stored)
            nodes[remotePath] = node
            return CloudDriveResult.Ok(info(node))
        }

        override suspend fun uploadLargeFile(
            remotePath: String,
            file: File,
            ifMatch: String?
        ): CloudDriveResult<CloudDriveItem> = uploadFile(remotePath, file.readBytes(), null, ifMatch)

        override suspend fun rename(fileId: String, newName: String): CloudDriveResult<CloudDriveItem> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun move(
            fileId: String,
            targetFolderId: String,
            newName: String?
        ): CloudDriveResult<CloudDriveItem> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun delete(fileId: String, permanent: Boolean): CloudDriveResult<Unit> {
            val node = nodes.values.firstOrNull { it.id == fileId }
                ?: return CloudDriveResult.Ok(Unit)
            if (node.name in failDeleteNames) {
                return CloudDriveResult.Err(CloudDriveError.Network("模拟删除失败：${node.name}"))
            }
            nodes.remove(node.path)
            events.add("delete:${node.name}")
            return CloudDriveResult.Ok(Unit)
        }

        override suspend fun patchFileTime(
            fileId: String,
            createdMillis: Long?,
            modifiedMillis: Long?
        ): CloudDriveResult<CloudDriveItem> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun quota(): CloudDriveResult<CloudDriveQuota> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))

        override suspend fun accountInfo(): CloudDriveResult<CloudDriveAccountInfo> =
            CloudDriveResult.Err(CloudDriveError.InvalidResponse("unused"))
    }
}
