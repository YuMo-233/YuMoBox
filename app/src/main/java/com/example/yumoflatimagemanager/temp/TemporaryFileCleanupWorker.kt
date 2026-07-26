package com.example.yumoflatimagemanager.temp

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

class TemporaryFileCleanupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val tempDir = File(StoragePathCompat.getYuMoBoxDirectory(applicationContext), "temporary")
            if (tempDir.exists()) {
                tempDir.listFiles()?.forEach { it.delete() }
                tempDir.delete()
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "temporary_file_cleanup"
        private const val DELAY_MINUTES = 1L

        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<TemporaryFileCleanupWorker>()
                .setInitialDelay(DELAY_MINUTES, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
