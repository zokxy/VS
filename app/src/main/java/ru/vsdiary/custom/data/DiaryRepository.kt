package ru.vsdiary.custom.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import ru.vsdiary.custom.widget.ScheduleWidgetUpdater
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val Context.diaryStore by preferencesDataStore(name = "vs_diary_store")

class DiaryRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val stateKey = stringPreferencesKey("diary_state_v1")

    val stateFlow: Flow<DiaryState> = context.diaryStore.data.map { prefs ->
        val raw = prefs[stateKey]
        if (raw.isNullOrBlank()) {
            DiaryState()
        } else {
            runCatching { json.decodeFromString<DiaryState>(raw) }.getOrDefault(DiaryState())
        }
    }

    suspend fun getState(): DiaryState = stateFlow.first()

    suspend fun updateState(transform: (DiaryState) -> DiaryState) {
        context.diaryStore.edit { prefs ->
            val current = prefs[stateKey]?.let {
                runCatching { json.decodeFromString<DiaryState>(it) }.getOrNull()
            } ?: DiaryState()
            val updated = transform(current)
            prefs[stateKey] = json.encodeToString(updated)
        }
        ScheduleWidgetUpdater.updateAllWidgets(context)
    }

    suspend fun updateTheme(transform: (ThemeConfig) -> ThemeConfig) {
        updateState { it.copy(theme = transform(it.theme)) }
    }

    suspend fun toggleHomework(id: String) {
        updateState { state ->
            state.copy(
                homework = state.homework.map {
                    if (it.id == id) it.copy(completed = !it.completed) else it
                }
            )
        }
    }

    suspend fun addHomework(subject: String, task: String, daysLeft: Int) {
        val short = subject.take(4)
        val label = when (daysLeft) {
            0 -> "сегодня"
            1 -> "завтра"
            else -> "$daysLeft дн"
        }
        val item = HomeworkItem(
            id = "hw_${System.currentTimeMillis()}",
            subject = subject,
            shortName = short,
            task = task,
            dueLabel = label,
            daysLeft = daysLeft
        )
        updateState { it.copy(homework = listOf(item) + it.homework) }
    }

    suspend fun addLesson(
        dayOfWeek: Int,
        number: Int,
        subject: String,
        room: String,
        startTime: String,
        endTime: String
    ) {
        val short = if (subject.length > 7) subject.take(5) + "." else subject
        val item = LessonItem(
            id = "ls_${System.currentTimeMillis()}",
            dayOfWeek = dayOfWeek,
            number = number,
            subject = subject,
            shortName = short,
            room = room,
            startTime = startTime,
            endTime = endTime
        )
        updateState { state ->
            val filtered = state.lessons.filterNot { it.dayOfWeek == dayOfWeek && it.number == number }
            state.copy(lessons = (filtered + item).sortedWith(compareBy({ it.dayOfWeek }, { it.number })))
        }
    }

    suspend fun deleteLesson(id: String) {
        updateState { state ->
            state.copy(lessons = state.lessons.filterNot { it.id == id })
        }
    }

    suspend fun applySyncedData(
        lessons: List<LessonItem>?,
        homework: List<HomeworkItem>?,
        marks: List<SubjectMarks>?,
        logUrl: String,
        preview: String
    ) {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
        updateState { state ->
            val newLogs = (listOf(SyncLogEntry(logUrl, stamp, preview.take(260))) + state.syncLogs).take(25)
            state.copy(
                lessons = if (!lessons.isNullOrEmpty()) lessons else state.lessons,
                homework = if (!homework.isNullOrEmpty()) homework else state.homework,
                marks = if (!marks.isNullOrEmpty()) marks else state.marks,
                lastSyncTime = stamp,
                isAuthenticated = true,
                syncLogs = newLogs
            )
        }
    }

    suspend fun markAuthenticated() {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
        updateState { it.copy(isAuthenticated = true, lastSyncTime = stamp) }
    }
}
