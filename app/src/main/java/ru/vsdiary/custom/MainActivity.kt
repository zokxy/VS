package ru.vsdiary.custom

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.DiaryState
import ru.vsdiary.custom.sync.DiaryNotifier
import ru.vsdiary.custom.sync.DirectApiSync
import ru.vsdiary.custom.sync.LiveSyncService
import ru.vsdiary.custom.ui.screens.DiaryAppScreen
import ru.vsdiary.custom.ui.theme.VsDiaryTheme
import ru.vsdiary.custom.widget.WidgetSyncWorker

class MainActivity : ComponentActivity() {

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DiaryNotifier.ensureChannels(applicationContext)
        requestNotificationPermissionIfNeeded()

        WidgetSyncWorker.schedule(applicationContext)
        WidgetSyncWorker.syncNow(applicationContext)

        setContent {
            val repo = remember { DiaryRepository(applicationContext) }
            val state by repo.stateFlow.collectAsState(initial = DiaryState())

            LaunchedEffect(state.theme.liveSyncEnabled, state.isAuthenticated) {
                LiveSyncService.syncRunningState(
                    applicationContext,
                    enabled = state.theme.liveSyncEnabled,
                    authenticated = state.isAuthenticated
                )
            }

            VsDiaryTheme(config = state.theme) {
                DiaryAppScreen(state = state, repo = repo)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val repo = DiaryRepository(applicationContext)
            val st = repo.getState()
            if (st.isAuthenticated && st.endpoints.isNotEmpty()) {
                DirectApiSync.pollNow(applicationContext, repo, fullYear = false, notifyDiffs = true)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
