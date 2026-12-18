package com.example.yumoflatimagemanager.data.cloud.migration

import android.content.Context
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.sync.media.CloudDriveClients
import java.io.File

/**
 * 生产环境装配 AlbumMigrationEngine（Item 407 阶段 B）：
 * 客户端走现有 [CloudDriveClients.forAccount]，任务仓库与切主走 CloudStore 实现，
 * 临时目录放 `context.cacheDir/album_migration`，不改任何 schema。
 */
object AlbumMigrationFactory {

    fun createEngine(context: Context, store: CloudStore): AlbumMigrationEngine {
        val appContext = context.applicationContext
        return AlbumMigrationEngine(
            clientFor = { accountId -> CloudDriveClients.forAccount(accountId, appContext) },
            store = CloudStoreAlbumMigrationStore(store),
            switcher = CloudStoreAlbumSwitcher(store),
            clock = { System.currentTimeMillis() },
            workDir = File(appContext.cacheDir, "album_migration"),
            providerOf = { accountId -> store.accountById(accountId)?.provider },
            accountOf = { accountId -> store.accountById(accountId) },
        )
    }

    suspend fun start(
        context: Context,
        sourceAccountId: String,
        targetAccountId: String,
        albumName: String,
    ): MigrationOutcome {
        val store = CloudStore(context.applicationContext)
        return try {
            createEngine(context, store).start(sourceAccountId, targetAccountId, albumName)
        } finally {
            runCatching { store.close() }
        }
    }

    suspend fun recover(context: Context, migrationId: String): MigrationOutcome {
        val store = CloudStore(context.applicationContext)
        return try {
            createEngine(context, store).recover(migrationId)
        } finally {
            runCatching { store.close() }
        }
    }
}
