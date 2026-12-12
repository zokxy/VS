package ru.vsdiary.custom.sync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.widget.ScheduleWidgetUpdater
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class LiveSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = DiaryNotifier.buildLiveNotification(
            this,
            "Отслеживаю новые оценки и ДЗ..."
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    DiaryNotifier.LIVE_NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(DiaryNotifier.LIVE_NOTIF_ID, notif)
            }
        }

        startLoop()
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    private fun startLoop() {
        if (pollJob?.isActive == true) return
        val repo = DiaryRepository(applicationContext)

        pollJob = serviceScope.launch {
            var headlessTick = 0
            while (isActive) {
                val state = repo.getState()
                if (!state.theme.liveSyncEnabled || !state.isAuthenticated) {
                    stopSelf()
                    return@launch
                }

                val intervalMs = (state.theme.liveSyncIntervalSec.coerceIn(30, 600)) * 1000L
                val result = if (state.endpoints.isNotEmpty()) {
                    DirectApiSync.pollNow(
                        context = applicationContext,
                        repo = repo,
                        fullYear = false,
                        notifyDiffs = true
                    )
                } else if (headlessTick % 5 == 0) {
                    runCatching { HeadlessSync.run(applicationContext, repo, notifyDiffs = true) }
                        .getOrDefault(SyncResult.NO_DATA)
                } else {
                    SyncResult.NO_DATA
                }
                headlessTick++

                if (result == SyncResult.NEEDS_LOGIN) {
                    repo.updateState { it.copy(isAuthenticated = false) }
                    stopSelf()
                    return@launch
                }

                ScheduleWidgetUpdater.updateAllWidgets(applicationContext)
                val nowStr = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
                val statusLine = "Обновлено в $nowStr · интервал ${state.theme.liveSyncIntervalSec}с"
                runCatching {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                    nm.notify(DiaryNotifier.LIVE_NOTIF_ID, DiaryNotifier.buildLiveNotification(applicationContext, statusLine))
                }

                delay(intervalMs)
            }
        }
    }

    override fun onDestroy() {
        pollJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "ru.vsdiary.custom.STOP_LIVE"

        fun syncRunningState(context: Context, enabled: Boolean, authenticated: Boolean) {
            if (enabled && authenticated) {
                val intent = Intent(context, LiveSyncService::class.java)
                runCatching { ContextCompat.startForegroundService(context, intent) }
            } else {
                val intent = Intent(context, LiveSyncService::class.java).apply { action = ACTION_STOP }
                runCatching { context.stopService(intent) }
            }
        }
    }
}
