package com.example.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.SupervisorApplication
import com.example.data.repository.VisitSyncEngineResult

class VisitSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SupervisorApplication ?: return Result.failure()
        val syncVisitsUseCase = app.appContainer.syncVisitsUseCase
        return when (val outcome = syncVisitsUseCase()) {
            is VisitSyncEngineResult.Success -> Result.success()
            is VisitSyncEngineResult.Unauthenticated -> Result.failure()
        }
    }

    companion object {
        const val WORK_NAME = "VisitSyncWork"
        const val TAG = "visit_sync"
    }
}
