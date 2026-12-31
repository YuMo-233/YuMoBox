package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.auth.TokenOutcome
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit

class AliyunCloudDriveClientTest {

    private var server: MockWebServer? = null

    @After
    fun tearDown() {
        server?.shutdown()
    }

    private fun startServer(): MockWebServer {
        val started = MockWebServer()
        started.start()
        server = started
        return started
    }

    private fun client(
        mockServer: MockWebServer,
        tokenSource: CloudDriveTokenSource,
        driveId: String? = "drv-1",
        partSizeBytes: Int = 8 * 1024 * 1024
    ): AliyunCloudDriveClient = AliyunCloudDriveClient(
        accountId = "ali-acc-1",
        tokenSource = tokenSource,
        baseUrl = mockServer.url("/").toString().trimEnd('/'),
        httpClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .writeTimeout(2, TimeUnit.SECONDS)
            .build(),
        driveId = driveId,
        partSizeBytes = partSizeBytes
    )

    private class FakeTokenSource(
        initial: TokenOutcome = TokenOutcome.Success("token-1"),
        private val refreshResult: TokenOutcome = TokenOutcome.Success("token-2")
    ) : CloudDriveTokenSource {
        private var current: TokenOutcome = initial
        var accessCalls = 0
        var refreshCalls = 0
        var lastRefreshProvider: CloudProvider? = null

        override suspend fun accessToken(accountId: String): TokenOutcome {
            accessCalls++
            return current
        }

        override suspend fun refreshAccessToken(accountId: String, provider: CloudProvider): TokenOutcome {
            refreshCalls++
            lastRefreshProvider = provider
            if (refreshResult is TokenOutcome.Success) current = refreshResult
            return refreshResult
        }
    }

    @Test
    fun listChildren_resolvesPathAndPaginationMarker() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"file_id":"folder-1","name":"album","type":"folder","parent_file_id":"root","drive_id":"drv-1"}"""
            )
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"items":[{"file_id":"f1","name":"a.jpg","type":"file","size":123,"created_at":"2024-01-02T03:04:05.000Z","updated_at":"2024-01-03T03:04:05.000Z","content_hash":"abc","content_hash_name":"sha1","parent_file_id":"folder-1","mime_type":"image/jpeg","category":"image"},{"file_id":"d1","name":"sub","type":"folder"}],"next_marker":"m3"}"""
            )
        )

        val result = client(mockServer, FakeTokenSource()).listChildren(
            folderPath = "YuMoBox/album",
            cursor = "m2",
            limit = 50
        )
        val page = (result as CloudDriveResult.Ok<CloudDrivePage>).value
        assertThat(page.nextCursor).isEqualTo("m3")
        assertThat(page.items).hasSize(2)
        val file = page.items[0]
        assertThat(file.id).isEqualTo("f1")
        assertThat(file.name).isEqualTo("a.jpg")
        assertThat(file.isFolder).isFalse()
        assertThat(file.sizeBytes).isEqualTo(123L)
        assertThat(file.createdMillis).isEqualTo(Instant.parse("2024-01-02T03:04:05.000Z").toEpochMilli())
        assertThat(file.modifiedMillis).isEqualTo(Instant.parse("2024-01-03T03:04:05.000Z").toEpochMilli())
        assertThat(file.contentHash).isEqualTo("abc")
        assertThat(file.hashAlgorithm).isEqualTo(CloudContentHashAlgorithm.SHA1)
        assertThat(file.mimeType).isEqualTo("image/jpeg")
        assertThat(file.parentId).isEqualTo("folder-1")
        assertThat(page.items[1].isFolder).isTrue()

        val pathReq = mockServer.takeRequest()
        assertThat(pathReq.path).isEqualTo("/adrive/v1.0/openFile/get_by_path")
        assertThat(pathReq.getHeader("Authorization")).isEqualTo("Bearer token-1")
        assertThat(pathReq.body.readUtf8()).contains("\"file_path\":\"/YuMoBox/album\"")
    }

    @Test
    fun listChildren_listRequestBodyCarriesMarkerAndLimit() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"file_id":"folder-1","name":"album","type":"folder"}"""
            )
        )
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[],"next_marker":""}"""))

        val result = client(mockServer, FakeTokenSource()).listChildren(
            folderPath = "YuMoBox/album",
            cursor = "m2",
            limit = 50
        )
        val page = (result as CloudDriveResult.Ok<CloudDrivePage>).value
        assertThat(page.nextCursor).isNull()
        mockServer.takeRequest()
        val listReq = mockServer.takeRequest()
        assertThat(listReq.path).isEqualTo("/adrive/v1.0/openFile/list")
        val body = listReq.body.readUtf8()
        assertThat(body).contains("\"drive_id\":\"drv-1\"")
        assertThat(body).contains("\"parent_file_id\":\"folder-1\"")
        assertThat(body).contains("\"marker\":\"m2\"")
        assertThat(body).contains("\"limit\":50")
    }

    @Test
    fun `目录游标循环不能返回缺页的全量树`() = runBlocking {
        val mock = startServer()
        val folder = """{"file_id":"root-albums","type":"folder"}"""
        mock.enqueue(MockResponse().setBody(folder))
        for (marker in listOf("a", "b", "a")) {
            mock.enqueue(MockResponse().setBody("""{"items":[],"next_marker":"$marker"}"""))
        }
        val result = client(mock, FakeTokenSource()).listAlbumTree("YuMoBox")
        assertThat((result as CloudDriveResult.Err).error).isInstanceOf(CloudDriveError.InvalidResponse::class.java)
        assertThat(mock.requestCount).isEqualTo(4)
    }

    @Test
    fun `相册子页缺少条目列表时中止且按目录身份翻页`() = runBlocking {
        val mock = startServer()
        mock.enqueue(MockResponse().setBody("""{"file_id":"root-albums","type":"folder"}"""))
        mock.enqueue(MockResponse().setBody("""{"items":[{"file_id":"d1","type":"folder","name":"旅行"}]}"""))
        mock.enqueue(MockResponse().setBody("""{"items":[{"file_id":"f1","type":"file","name":"a.jpg"}],"next_marker":"b"}"""))
        mock.enqueue(MockResponse().setBody("""{"next_marker":""}"""))
        val result = client(mock, FakeTokenSource()).listAlbumTree("YuMoBox")
        assertThat((result as CloudDriveResult.Err).error).isInstanceOf(CloudDriveError.InvalidResponse::class.java)
        assertThat(mock.requestCount).isEqualTo(4)
        mock.takeRequest()
        mock.takeRequest()
        repeat(2) {
            assertThat(mock.takeRequest().body.readUtf8()).contains("\"parent_file_id\":\"d1\"")
        }
    }

    @Test
    fun getDownloadUrl_returnsDirectUrl() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"url":"https://dl.example/f1","expiration":"2024-01-01T00:00:00Z"}""")
        )
        val result = client(mockServer, FakeTokenSource()).getDownloadUrl("f1")
        assertThat((result as CloudDriveResult.Ok<String>).value).isEqualTo("https://dl.example/f1")
        val req = mockServer.takeRequest()
        assertThat(req.path).isEqualTo("/adrive/v1.0/openFile/getDownloadUrl")
        assertThat(req.body.readUtf8()).contains("\"file_id\":\"f1\"")
    }

    @Test
    fun readTextFile_successReturnsTextRemoteIdAndETag() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"file_id":"f1","name":"cloud-hash-map.json","type":"file","size":2}"""
            )
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"url":"__DL__"}""".replace("__DL__", mockServer.url("/dl/f1").toString()))
        )
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val result = client(mockServer, FakeTokenSource()).readTextFile("YuMoBox/cloud-hash-map.json")
        val file = (result as CloudDriveResult.Ok<CloudDriveTextFile?>).value!!
        assertThat(file.text).isEqualTo("{}")
        assertThat(file.remoteId).isEqualTo("f1")
        assertThat(file.eTag).isNull()
        val pathReq = mockServer.takeRequest()
        assertThat(pathReq.path).isEqualTo("/adrive/v1.0/openFile/get_by_path")
        assertThat(pathReq.body.readUtf8()).contains("\"file_path\":\"/YuMoBox/cloud-hash-map.json\"")
        val urlReq = mockServer.takeRequest()
        assertThat(urlReq.path).isEqualTo("/adrive/v1.0/openFile/getDownloadUrl")
        assertThat(urlReq.body.readUtf8()).contains("\"file_id\":\"f1\"")
        assertThat(mockServer.takeRequest().path).isEqualTo("/dl/f1")
    }

    @Test
    fun readTextFile_missingPathReturnsOkNull() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"code":"NotFound.File","message":"gone"}""")
        )
        val result = client(mockServer, FakeTokenSource()).readTextFile("YuMoBox/none.json")
        assertThat(result).isInstanceOf(CloudDriveResult.Ok::class.java)
        assertThat((result as CloudDriveResult.Ok<CloudDriveTextFile?>).value).isNull()
        assertThat(mockServer.requestCount).isEqualTo(1)
    }

    @Test
    fun readTextFile_errorReturnsErr() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(500).setBody("""{"code":"InternalError","message":"boom"}""")
        )
        val result = client(mockServer, FakeTokenSource()).readTextFile("YuMoBox/cloud-hash-map.json")
        assertThat(result).isInstanceOf(CloudDriveResult.Err::class.java)
        assertThat((result as CloudDriveResult.Err).error).isInstanceOf(CloudDriveError.Http::class.java)
    }

    @Test
    fun readTextFile_emptyFileReturnsOkEmptyString() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"file_id":"f-empty","name":"empty.json","type":"file","size":0}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"url":"__DL__"}""".replace("__DL__", mockServer.url("/dl/empty").toString()))
        )
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody(""))
        val result = client(mockServer, FakeTokenSource()).readTextFile("YuMoBox/empty.json")
        val file = (result as CloudDriveResult.Ok<CloudDriveTextFile?>).value!!
        assertThat(file.text).isEmpty()
        assertThat(file.remoteId).isEqualTo("f-empty")
    }

    @Test
    fun ensureFolder_conflictResolvesExistingFolder() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"file_id":"folder-parent","name":"album","type":"folder"}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(409).setBody("""{"code":"AlreadyExist.File","message":"exists"}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"file_id":"folder-2","name":"旅行","type":"folder"}""")
        )
        val result = client(mockServer, FakeTokenSource()).ensureFolder("YuMoBox/album", "旅行")
        assertThat(result).isInstanceOf(CloudDriveResult.Ok::class.java)
        val parentReq = mockServer.takeRequest()
        assertThat(parentReq.path).isEqualTo("/adrive/v1.0/openFile/get_by_path")
        assertThat(parentReq.body.readUtf8()).contains("\"file_path\":\"/YuMoBox/album\"")
        val createReq = mockServer.takeRequest()
        assertThat(createReq.path).isEqualTo("/adrive/v1.0/openFile/create")
        val createBody = createReq.body.readUtf8()
        assertThat(createBody).contains("\"parent_file_id\":\"folder-parent\"")
        assertThat(createBody).contains("\"type\":\"folder\"")
        assertThat(createBody).contains("\"check_name_mode\":\"refuse\"")
        val lookupReq = mockServer.takeRequest()
        assertThat(lookupReq.path).isEqualTo("/adrive/v1.0/openFile/get_by_path")
        assertThat(lookupReq.body.readUtf8()).contains("\"file_path\":\"/YuMoBox/album/旅行\"")
    }

    @Test
    fun uploadFile_createUploadUrlPutCompleteFlow() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"file_id":"parent-1","name":"旅行","type":"folder"}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"file_id":"f-new","upload_id":"u-1","exist":false}"""
            )
        )
        val uploadUrl = mockServer.url("/upload/part-1").toString()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"drive_id":"drv-1","file_id":"f-new","upload_id":"u-1","part_info_list":[{"part_number":1,"upload_url":"$uploadUrl"}]}"""
            )
        )
        mockServer.enqueue(MockResponse().setResponseCode(200))
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"file_id":"f-new","name":"a.jpg","size":4,"content_hash":"hash-1"}"""
            )
        )

        val result = client(mockServer, FakeTokenSource()).uploadFile(
            remotePath = "YuMoBox/album/旅行/a.jpg",
            bytes = "data".toByteArray(),
            mimeType = "image/jpeg",
            ifMatch = null
        )
        val item = (result as CloudDriveResult.Ok<CloudDriveItem>).value
        assertThat(item.id).isEqualTo("f-new")
        assertThat(item.name).isEqualTo("a.jpg")
        assertThat(item.sizeBytes).isEqualTo(4L)
        assertThat(item.contentHash).isEqualTo("hash-1")

        val lookupReq = mockServer.takeRequest()
        assertThat(lookupReq.path).isEqualTo("/adrive/v1.0/openFile/get_by_path")
        val createReq = mockServer.takeRequest()
        assertThat(createReq.path).isEqualTo("/adrive/v1.0/openFile/create")
        val createBody = createReq.body.readUtf8()
        assertThat(createBody).contains("\"parent_file_id\":\"parent-1\"")
        assertThat(createBody).contains("\"check_name_mode\":\"overwrite\"")
        assertThat(createBody).contains("\"size\":4")
        val urlReq = mockServer.takeRequest()
        assertThat(urlReq.path).isEqualTo("/adrive/v1.0/openFile/getUploadUrl")
        assertThat(urlReq.body.readUtf8()).contains("\"part_number\":1")
        val putReq = mockServer.takeRequest()
        assertThat(putReq.method).isEqualTo("PUT")
        assertThat(putReq.path).isEqualTo("/upload/part-1")
        assertThat(putReq.body.readUtf8()).isEqualTo("data")
        val completeReq = mockServer.takeRequest()
        assertThat(completeReq.path).isEqualTo("/adrive/v1.0/openFile/complete")
        assertThat(completeReq.body.readUtf8()).contains("\"upload_id\":\"u-1\"")
    }

    @Test
    fun uploadFile_withIfMatchRefusesExistingName() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"file_id":"parent-1","name":"x","type":"folder"}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(409).setBody("""{"code":"AlreadyExist.File","message":"exists"}""")
        )
        val result = client(mockServer, FakeTokenSource()).uploadFile(
            remotePath = "YuMoBox/album/x/a.jpg",
            bytes = "data".toByteArray(),
            mimeType = null,
            ifMatch = "etag-1"
        )
        assertThat(result).isInstanceOf(CloudDriveResult.Err::class.java)
        val err = (result as CloudDriveResult.Err).error
        assertThat(err).isInstanceOf(CloudDriveError.Conflict::class.java)
        mockServer.takeRequest()
        val createReq = mockServer.takeRequest()
        assertThat(createReq.body.readUtf8()).contains("\"check_name_mode\":\"refuse\"")
    }

    @Test
    fun uploadLargeFile_multipartSequentialPut() = runBlocking {
        val mockServer = startServer()
        val local = File.createTempFile("aliyun-part-test", ".bin")
        try {
            local.writeBytes("abcdefghij".toByteArray())
            mockServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"file_id":"parent-1","name":"x","type":"folder"}""")
            )
            mockServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"file_id":"f-big","upload_id":"u-big"}""")
            )
            val url1 = mockServer.url("/upload/p1").toString()
            val url2 = mockServer.url("/upload/p2").toString()
            val url3 = mockServer.url("/upload/p3").toString()
            mockServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"part_info_list":[{"part_number":1,"upload_url":"$url1"},{"part_number":2,"upload_url":"$url2"},{"part_number":3,"upload_url":"$url3"}]}"""
                )
            )
            mockServer.enqueue(MockResponse().setResponseCode(200))
            mockServer.enqueue(MockResponse().setResponseCode(200))
            mockServer.enqueue(MockResponse().setResponseCode(200))
            mockServer.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"file_id":"f-big","name":"big.bin","size":10,"content_hash":"hash-big"}"""
                )
            )

            val result = client(mockServer, FakeTokenSource(), partSizeBytes = 4).uploadLargeFile(
                remotePath = "YuMoBox/album/x/big.bin",
                file = local,
                ifMatch = null
            )
            val item = (result as CloudDriveResult.Ok<CloudDriveItem>).value
            assertThat(item.id).isEqualTo("f-big")
            assertThat(item.name).isEqualTo("big.bin")
            assertThat(item.sizeBytes).isEqualTo(10L)
            mockServer.takeRequest()
            mockServer.takeRequest()
            val urlReq = mockServer.takeRequest()
            assertThat(urlReq.path).isEqualTo("/adrive/v1.0/openFile/getUploadUrl")
            val urlBody = urlReq.body.readUtf8()
            assertThat(urlBody).contains("\"part_number\":1")
            assertThat(urlBody).contains("\"part_number\":2")
            assertThat(urlBody).contains("\"part_number\":3")
            val put1 = mockServer.takeRequest()
            assertThat(put1.path).isEqualTo("/upload/p1")
            assertThat(put1.body.readUtf8()).isEqualTo("abcd")
            val put2 = mockServer.takeRequest()
            assertThat(put2.path).isEqualTo("/upload/p2")
            assertThat(put2.body.readUtf8()).isEqualTo("efgh")
            val put3 = mockServer.takeRequest()
            assertThat(put3.path).isEqualTo("/upload/p3")
            assertThat(put3.body.readUtf8()).isEqualTo("ij")
            val completeReq = mockServer.takeRequest()
            assertThat(completeReq.path).isEqualTo("/adrive/v1.0/openFile/complete")
        } finally {
            local.delete()
        }
    }

    @Test
    fun renameMoveDelete_endpointsAndBodies() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"file_id":"f1","name":"new.jpg","type":"file"}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"file_id":"f1","drive_id":"drv-1"}""")
        )
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        mockServer.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"code":"NotFound.File","message":"gone"}""")
        )
        val client = client(mockServer, FakeTokenSource())

        val renamed = client.rename("f1", "new.jpg")
        assertThat((renamed as CloudDriveResult.Ok<CloudDriveItem>).value.name).isEqualTo("new.jpg")
        val renameReq = mockServer.takeRequest()
        assertThat(renameReq.path).isEqualTo("/adrive/v1.0/openFile/update")
        assertThat(renameReq.body.readUtf8()).contains("\"name\":\"new.jpg\"")

        val moved = client.move("f1", "target-folder", "moved.jpg")
        val movedItem = (moved as CloudDriveResult.Ok<CloudDriveItem>).value
        assertThat(movedItem.id).isEqualTo("f1")
        assertThat(movedItem.name).isEqualTo("moved.jpg")
        assertThat(movedItem.parentId).isEqualTo("target-folder")
        val moveReq = mockServer.takeRequest()
        assertThat(moveReq.path).isEqualTo("/adrive/v1.0/openFile/move")
        val moveBody = moveReq.body.readUtf8()
        assertThat(moveBody).contains("\"to_parent_file_id\":\"target-folder\"")
        assertThat(moveBody).contains("\"new_name\":\"moved.jpg\"")

        assertThat(client.delete("f1", permanent = false))
            .isInstanceOf(CloudDriveResult.Ok::class.java)
        val trashReq = mockServer.takeRequest()
        assertThat(trashReq.path).isEqualTo("/adrive/v1.0/openFile/recyclebin/trash")
        assertThat(trashReq.body.readUtf8()).contains("\"file_id\":\"f1\"")

        assertThat(client.delete("f1", permanent = true))
            .isInstanceOf(CloudDriveResult.Ok::class.java)
        val deleteReq = mockServer.takeRequest()
        assertThat(deleteReq.path).isEqualTo("/adrive/v1.0/openFile/delete")

        assertThat(client.delete("f1", permanent = false))
            .isInstanceOf(CloudDriveResult.Ok::class.java)
        val notFoundReq = mockServer.takeRequest()
        assertThat(notFoundReq.path).isEqualTo("/adrive/v1.0/openFile/recyclebin/trash")
    }

    @Test
    fun quotaAndAccountInfo_useSpaceInfoAndDriveInfo() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"user_id":"user-1","name":"张三","avatar":"https://avatar.example/a.png","default_drive_id":"drv-2"}"""
            )
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"file_id":"folder-1","name":"album","type":"folder"}"""
            )
        )
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[]}"""))
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"personal_space_info":{"used_size":10,"total_size":100}}"""
            )
        )
        val client = client(mockServer, FakeTokenSource(), driveId = null)

        val info = client.accountInfo()
        val account = (info as CloudDriveResult.Ok<CloudDriveAccountInfo>).value
        assertThat(account.providerAccountId).isEqualTo("user-1")
        assertThat(account.displayName).isEqualTo("张三")
        assertThat(account.avatarUrl).isEqualTo("https://avatar.example/a.png")
        val infoReq = mockServer.takeRequest()
        assertThat(infoReq.path).isEqualTo("/adrive/v1.0/user/getDriveInfo")

        client.listChildren("YuMoBox")
        val pathReq = mockServer.takeRequest()
        assertThat(pathReq.path).isEqualTo("/adrive/v1.0/openFile/get_by_path")
        assertThat(pathReq.body.readUtf8()).contains("\"drive_id\":\"drv-2\"")
        mockServer.takeRequest()

        val quota = client.quota()
        val q = (quota as CloudDriveResult.Ok<CloudDriveQuota>).value
        assertThat(q.totalBytes).isEqualTo(100L)
        assertThat(q.usedBytes).isEqualTo(10L)
        val quotaReq = mockServer.takeRequest()
        assertThat(quotaReq.path).isEqualTo("/adrive/v1.0/user/getSpaceInfo")
    }

    @Test
    fun unauthorized_refreshesOnceAndRetriesWithNewToken() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"code":"AccessTokenExpired","message":"expired"}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"url":"https://dl.example/f1"}""")
        )
        val tokens = FakeTokenSource(
            initial = TokenOutcome.Success("token-1"),
            refreshResult = TokenOutcome.Success("token-2")
        )
        val result = client(mockServer, tokens).getDownloadUrl("f1")
        assertThat((result as CloudDriveResult.Ok<String>).value).isEqualTo("https://dl.example/f1")
        assertThat(tokens.accessCalls).isEqualTo(1)
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(tokens.lastRefreshProvider).isEqualTo(CloudProvider.ALIYUN)
        val firstReq = mockServer.takeRequest()
        assertThat(firstReq.getHeader("Authorization")).isEqualTo("Bearer token-1")
        val secondReq = mockServer.takeRequest()
        assertThat(secondReq.getHeader("Authorization")).isEqualTo("Bearer token-2")
    }

    @Test
    fun unauthorized_retryStillUnauthorizedReturnsExplicitErrorWithoutSecondRefresh() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"code":"AccessTokenInvalid","message":"bad"}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"code":"AccessTokenInvalid","message":"bad"}""")
        )
        val tokens = FakeTokenSource(refreshResult = TokenOutcome.Success("token-2"))
        val result = client(mockServer, tokens).getDownloadUrl("f1")
        val error = (result as CloudDriveResult.Err).error
        assertThat(error).isInstanceOf(CloudDriveError.Unauthorized::class.java)
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(mockServer.requestCount).isEqualTo(2)
    }

    @Test
    fun refreshNeedsReauth_returnsExplicitNeedsReauthError() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"code":"AccessTokenExpired","message":"expired"}""")
        )
        val tokens = FakeTokenSource(refreshResult = TokenOutcome.NeedsReauth)
        val result = client(mockServer, tokens).getDownloadUrl("f1")
        val error = (result as CloudDriveResult.Err).error
        assertThat(error).isInstanceOf(CloudDriveError.NeedsReauth::class.java)
        assertThat(tokens.refreshCalls).isEqualTo(1)
        assertThat(mockServer.requestCount).isEqualTo(1)
    }

    @Test
    fun refreshTransientFailure_returnsExplicitAuthTemporaryError() = runBlocking {
        val mockServer = startServer()
        mockServer.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"code":"AccessTokenExpired","message":"expired"}""")
        )
        val tokens = FakeTokenSource(refreshResult = TokenOutcome.TransientFailure("timeout"))
        val result = client(mockServer, tokens).getDownloadUrl("f1")
        val error = (result as CloudDriveResult.Err).error
        assertThat(error).isInstanceOf(CloudDriveError.AuthTemporary::class.java)
        assertThat((error as CloudDriveError.AuthTemporary).reason).contains("timeout")
        assertThat(mockServer.requestCount).isEqualTo(1)
    }

    @Test
    fun initialTokenFailure_isExplicitAndSkipsNetwork() = runBlocking {
        val mockServer = startServer()
        val needsReauth = FakeTokenSource(initial = TokenOutcome.NeedsReauth)
        val r1 = client(mockServer, needsReauth).getDownloadUrl("f1")
        assertThat((r1 as CloudDriveResult.Err).error)
            .isInstanceOf(CloudDriveError.NeedsReauth::class.java)
        assertThat(needsReauth.refreshCalls).isEqualTo(0)

        val transient = FakeTokenSource(initial = TokenOutcome.TransientFailure("boom"))
        val r2 = client(mockServer, transient).getDownloadUrl("f1")
        assertThat((r2 as CloudDriveResult.Err).error)
            .isInstanceOf(CloudDriveError.AuthTemporary::class.java)
        assertThat(mockServer.requestCount).isEqualTo(0)
    }

    @Test
    fun dispatcher_selectsImplementationAndCapabilities() {
        val tokens = FakeTokenSource()
        val aliyun = CloudDriveClients.forProvider(CloudProvider.ALIYUN, "ali-acc-1", tokens)
        assertThat(aliyun).isInstanceOf(AliyunCloudDriveClient::class.java)
        assertThat(aliyun.provider).isEqualTo(CloudProvider.ALIYUN)
        assertThat(aliyun.capabilities.supportsDeltaSync).isFalse()
        assertThat(aliyun.capabilities.supportsContentHash).isTrue()
        assertThat(aliyun.capabilities.supportsPermanentDelete).isTrue()

        val oneDrive = CloudDriveClients.forProvider(CloudProvider.ONEDRIVE, "od-acc-1", tokens)
        assertThat(oneDrive).isInstanceOf(OneDriveCloudDriveClient::class.java)
        assertThat(oneDrive.provider).isEqualTo(CloudProvider.ONEDRIVE)
        assertThat(oneDrive.capabilities.supportsDeltaSync).isTrue()
        assertThat(oneDrive.capabilities.supportsContentHash).isFalse()
        assertThat(oneDrive.capabilities.supportsPermanentDelete).isFalse()
    }
}
