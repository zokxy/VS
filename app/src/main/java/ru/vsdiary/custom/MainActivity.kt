package ru.vsdiary.custom

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.DiaryState
import ru.vsdiary.custom.ui.screens.DiaryAppScreen
import ru.vsdiary.custom.ui.theme.VsDiaryTheme
import ru.vsdiary.custom.widget.WidgetSyncWorker

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WidgetSyncWorker.schedule(applicationContext)
        WidgetSyncWorker.syncNow(applicationContext)

        setContent {
            val repo = remember { DiaryRepository(applicationContext) }
            val state by repo.stateFlow.collectAsState(initial = DiaryState())

            VsDiaryTheme(config = state.theme) {
                DiaryAppScreen(state = state, repo = repo)
            }
        }
    }
}
