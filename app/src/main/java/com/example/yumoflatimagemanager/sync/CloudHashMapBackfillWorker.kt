package com.example.yumoflatimagemanager.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.yumoflatimagemanager.data.cloud.hashmap.CloudHashMapBackfill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 旧云图哈希懒补 Worker（Item 404 阶段 2f）：顺序一次一张，单轮最多 50 张、连续失败 3 张停。 */
class CloudHashMapBackfillWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val items = CloudHashMapBackfill.pendingItems(applicationContext)
            var processed = 0
            var consecutiveFailures = 0
            for (item in items) {
                if (processed >= MAX_ITEMS_PER_RUN) break
                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) break
                processed++
                val ok = try {
                    CloudHashMapBackfill.backfillOne(
                        context = applicationContext,
                        accountId = item.accountId,
                        remoteId = item.remoteId,
                        fileName = item.fileName
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "懒补异常 account=${item.accountId} remoteId=${item.remoteId}", e)
                    false
                }
                if (ok) consecutiveFailures = 0 else consecutiveFailures++
            }
        } catch (e: Exception) {
            Log.w(TAG, "懒补本轮失败", e)
        }
        Result.success()
    }

    companion object {
        private const val TAG = "CloudHashMapBackfillWorker"
        private const val MAX_ITEMS_PER_RUN = 50
        private const val MAX_CONSECUTIVE_FAILURES = 3
    }
}
