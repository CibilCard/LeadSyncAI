package com.leadsync.ai.engine

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.leadsync.ai.data.AppDatabase
import java.util.concurrent.TimeUnit

class RecordingSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            XiaomiRecordingScanner.scanAndAnalyze(applicationContext)
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "xiaomi_call_recording_sync"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<RecordingSyncWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}

class SingleReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val title = inputData.getString("title") ?: "Follow-Up Call Reminder"
        val body = inputData.getString("body") ?: "Open LeadSync AI to call back your lead."
        val id = inputData.getInt("id", 9001)
        NotificationHelper.showFollowUpPopup(applicationContext, id, title, body)
        return Result.success()
    }

    companion object {
        fun scheduleAfterMinutes(
            context: Context,
            phoneKey: String,
            contactName: String,
            summary: String,
            delayMinutes: Long
        ) {
            val data = Data.Builder()
                .putString("title", "Follow-Up Reminder: $contactName")
                .putString("body", summary.ifBlank { "Tap to call or WhatsApp $contactName" })
                .putInt("id", phoneKey.hashCode())
                .build()

            val req = OneTimeWorkRequestBuilder<SingleReminderWorker>()
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .setInputData(data)
                .build()

            WorkManager.getInstance(context).enqueue(req)
        }
    }
}

class DailyFollowUpDigestWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val dao = AppDatabase.getInstance(applicationContext).leadDao()
        val pending = dao.getFollowUpAndPositiveLeads()
        if (pending.isNotEmpty()) {
            val names = pending.take(3).joinToString(", ") { it.customerName }
            NotificationHelper.showFollowUpPopup(
                context = applicationContext,
                notificationId = 7777,
                title = "${pending.size} Positive / Follow-Up Leads Waiting",
                body = "Call back: $names${if (pending.size > 3) " + ${pending.size - 3} more" else ""}"
            )
        }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<DailyFollowUpDigestWorker>(4, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "followup_digest_popup",
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}
