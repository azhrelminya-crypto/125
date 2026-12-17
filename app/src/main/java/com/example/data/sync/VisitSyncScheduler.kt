package com.example.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

interface VisitSyncScheduler {
    fun scheduleSync()
    fun cancelSync()
}

class WorkManagerVisitSyncScheduler(
    private val context: Context
) : VisitSyncScheduler {

    override fun scheduleSync() {
        try {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val syncRequest = OneTimeWorkRequestBuilder<VisitSyncWorker>()
                .setConstraints(constraints)
                .addTag(VisitSyncWorker.TAG)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                VisitSyncWorker.WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                syncRequest
            )
        } catch (_: Exception) {
            // Safe fallback if WorkManager is unavailable in unit testing environments
        }
    }

    override fun cancelSync() {
        try {
            WorkManager.getInstance(context).cancelUniqueWork(VisitSyncWorker.WORK_NAME)
            WorkManager.getInstance(context).cancelAllWorkByTag(VisitSyncWorker.TAG)
        } catch (_: Exception) {
            // Safe fallback if WorkManager is unavailable in unit testing environments
        }
    }
}
