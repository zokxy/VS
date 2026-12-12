package ru.vsdiary.custom.widget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.sync.DirectApiSync
import ru.vsdiary.custom.sync.HeadlessSync
import ru.vsdiary.custom.sync.SyncResult
import java.util.concurrent.TimeUnit

class WidgetSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = DiaryRepository(applicationContext)
        val state = repo.getState()
        if (state.isAuthenticated) {
            var result = if (state.endpoints.isNotEmpty()) {
                runCatching {
                    DirectApiSync.pollNow(applicationContext, repo, fullYear = false, notifyDiffs = true)
                }.getOrDefault(SyncResult.NO_DATA)
            } else {
                SyncResult.NO_DATA
            }

            if (result == SyncResult.NO_DATA) {
                result = runCatching {
                    HeadlessSync.run(applicationContext, repo, notifyDiffs = true)
                }.getOrDefault(SyncResult.NO_DATA)
            }

            if (result == SyncResult.NEEDS_LOGIN) {
                repo.updateState { it.copy(isAuthenticated = false) }
            }
        }
        ScheduleWidgetUpdater.updateAllWidgets(applicationContext)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "vs_widget_periodic_refresh"
        private const val NOW_NAME = "vs_sync_now"

        private val netConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<WidgetSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(netConstraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun syncNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<WidgetSyncWorker>()
                .setConstraints(netConstraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NOW_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
