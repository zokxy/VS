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
import java.io.File
import java.time.LocalDate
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
                lessons = if (!lessons.isNullOrEmpty()) mergeLessons(state.lessons, lessons) else state.lessons,
                homework = if (!homework.isNullOrEmpty()) mergeHomework(state.homework, homework) else state.homework,
                marks = if (!marks.isNullOrEmpty()) chooseMarks(state.marks, marks) else state.marks,
                lastSyncTime = stamp,
                isAuthenticated = true,
                syncLogs = newLogs
            )
        }
    }

    /** Новые уроки заменяют только те даты, которые пришли в ответе; остальные недели сохраняются. */
    private fun mergeLessons(old: List<LessonItem>, new: List<LessonItem>): List<LessonItem> {
        val newDates = new.filter { it.date.isNotEmpty() }.map { it.date }.toSet()
        val hasUndatedNew = new.any { it.date.isEmpty() }
        val kept = old.filter { l ->
            when {
                l.date.isNotEmpty() -> l.date !in newDates
                l.id.startsWith("sync_") -> !(hasUndatedNew || newDates.isNotEmpty())
                else -> true
            }
        }
        return (kept + new)
            .sortedWith(compareBy({ it.date.ifEmpty { "0000" } }, { it.dayOfWeek }, { it.number }))
            .takeLast(2500)
    }

    private fun hwKey(h: HomeworkItem) = "${h.subject}|${h.task}|${h.date}"

    private fun mergeHomework(old: List<HomeworkItem>, new: List<HomeworkItem>): List<HomeworkItem> {
        if (old == SampleData.homework) return new
        val legacyId = Regex("sync_hw_\\d+")
        val today = LocalDate.now()
        val merged = LinkedHashMap<String, HomeworkItem>()
        old.filterNot { legacyId.matches(it.id) }.forEach { merged[hwKey(it)] = it }
        new.forEach { n ->
            val prev = merged[hwKey(n)]
            merged[hwKey(n)] = if (prev != null) n.copy(completed = prev.completed) else n
        }
        return merged.values.mapNotNull { h ->
            val d = runCatching { LocalDate.parse(h.date) }.getOrNull()
            when {
                d == null -> h
                d.isBefore(today.minusDays(14)) -> null
                else -> {
                    val (label, left) = ScheduleClock.dueLabel(d, today)
                    h.copy(dueLabel = label, daysLeft = left)
                }
            }
        }.sortedWith(compareBy({ it.completed }, { it.daysLeft }))
    }

    /** Оценки из частичных ответов не должны затирать более полный список. */
    private fun chooseMarks(old: List<SubjectMarks>, new: List<SubjectMarks>): List<SubjectMarks> {
        if (old == SampleData.marks) return new
        val oldTotal = old.sumOf { it.marks.size }
        val newTotal = new.sumOf { it.marks.size }
        return if (newTotal >= oldTotal) new else old
    }

    /** Сырые ответы сайта (для диагностики разбора). Не больше 2 ответов на один тип запроса. */
    fun appendRaw(url: String, body: String) {
        runCatching {
            synchronized(RAW_LOCK) {
                val file = File(context.filesDir, "vs_raw.txt")
                val existing = if (file.exists()) file.readText() else ""
                val key = url.replace(Regex("[0-9]+"), "#").take(160)
                val header = "### $key |"
                if (existing.split(header).size - 1 < 2) {
                    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm:ss"))
                    val block = "$header $stamp | $url\n${body.take(6000)}\n\n"
                    var all = existing + block
                    if (all.length > 120_000) {
                        val idx = all.indexOf("### ", all.length - 120_000)
                        all = if (idx >= 0) all.substring(idx) else block
                    }
                    file.writeText(all)
                }
            }
        }
    }

    fun readRaw(): String = runCatching {
        synchronized(RAW_LOCK) {
            val file = File(context.filesDir, "vs_raw.txt")
            if (file.exists()) file.readText() else ""
        }
    }.getOrDefault("")

    private companion object {
        val RAW_LOCK = Any()
    }

    suspend fun markAuthenticated() {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
        updateState { it.copy(isAuthenticated = true, lastSyncTime = stamp) }
    }
}
