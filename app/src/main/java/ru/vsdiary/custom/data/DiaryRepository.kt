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

    suspend fun clearSyncedData() {
        runCatching {
            synchronized(RAW_LOCK) {
                File(context.filesDir, "vs_raw.txt").delete()
                File(context.filesDir, "vs_dom.txt").delete()
            }
        }
        updateState { state ->
            state.copy(
                lessons = state.lessons.filter { it.id.startsWith("ls_") },
                homework = state.homework.filter { it.id.startsWith("hw_") },
                marks = emptyList(),
                lastSyncTime = "Очищено",
                syncLogs = emptyList()
            )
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
            val newLogs = (listOf(SyncLogEntry(logUrl, stamp, preview.take(300))) + state.syncLogs).take(35)
            state.copy(
                lessons = if (!lessons.isNullOrEmpty()) mergeLessons(state.lessons, lessons) else state.lessons,
                homework = if (!homework.isNullOrEmpty()) mergeHomework(state.homework, homework) else state.homework,
                marks = if (!marks.isNullOrEmpty()) mergeMarks(state.marks, marks) else state.marks,
                lastSyncTime = stamp,
                isAuthenticated = true,
                syncLogs = newLogs
            )
        }
    }

    private fun isSampleLesson(l: LessonItem): Boolean =
        SAMPLE_LESSON_IDS.contains(l.id)

    private fun isSampleHomework(h: HomeworkItem): Boolean =
        SAMPLE_HW_IDS.contains(h.id)

    private fun mergeLessons(old: List<LessonItem>, new: List<LessonItem>): List<LessonItem> {
        val realOld = old.filterNot { isSampleLesson(it) }
        val newDates = new.filter { it.date.isNotEmpty() }.map { it.date }.toSet()
        val newUndatedDays = new.filter { it.date.isEmpty() }.map { it.dayOfWeek }.toSet()

        val kept = realOld.filter { l ->
            when {
                l.id.startsWith("ls_") -> true
                l.date.isNotEmpty() -> l.date !in newDates
                newDates.isNotEmpty() -> false
                else -> l.dayOfWeek !in newUndatedDays
            }
        }
        return (kept + new)
            .distinctBy { "${it.date}_${it.dayOfWeek}_${it.number}_${it.subject.lowercase()}" }
            .sortedWith(compareBy({ it.date.ifEmpty { "0000" } }, { it.dayOfWeek }, { it.number }))
            .takeLast(2500)
    }

    private fun hwKey(h: HomeworkItem) =
        "${h.subject.trim().lowercase()}|${h.task.trim().lowercase()}|${h.date}"

    private fun mergeHomework(old: List<HomeworkItem>, new: List<HomeworkItem>): List<HomeworkItem> {
        val realOld = old.filterNot { isSampleHomework(it) }
        val legacyId = Regex("""sync_hw_\d+""")
        val today = LocalDate.now()
        val merged = LinkedHashMap<String, HomeworkItem>()
        realOld.filterNot { legacyId.matches(it.id) }.forEach { merged[hwKey(it)] = it }
        new.forEach { n ->
            val prev = merged[hwKey(n)]
            merged[hwKey(n)] = if (prev != null) n.copy(completed = prev.completed) else n
        }
        return merged.values.mapNotNull { h ->
            val d = runCatching { LocalDate.parse(h.date) }.getOrNull()
            when {
                d == null -> h
                d.isBefore(today.minusDays(21)) -> null
                else -> {
                    val (label, left) = ScheduleClock.dueLabel(d, today)
                    h.copy(dueLabel = label, daysLeft = left)
                }
            }
        }.sortedWith(compareBy({ it.completed }, { it.daysLeft }, { it.subject }))
    }

    private fun mergeMarks(old: List<SubjectMarks>, new: List<SubjectMarks>): List<SubjectMarks> {
        val base = if (old == SampleData.marks) emptyList() else old
        val bySubject = LinkedHashMap<String, SubjectMarks>()
        base.forEach { bySubject[it.subject.trim().lowercase()] = it }
        new.forEach { incoming ->
            val key = incoming.subject.trim().lowercase()
            val prev = bySubject[key]
            if (prev == null || incoming.marks.size >= prev.marks.size) {
                bySubject[key] = incoming
            }
        }
        return bySubject.values.sortedBy { it.subject }
    }

    fun appendRaw(url: String, body: String) {
        runCatching {
            synchronized(RAW_LOCK) {
                val file = File(context.filesDir, "vs_raw.txt")
                val existing = if (file.exists()) file.readText() else ""
                val key = url.replace(Regex("""[0-9]+"""), "#").take(160)
                val header = "### $key |"
                if (existing.split(header).size - 1 < 2) {
                    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm:ss"))
                    val block = "$header $stamp | $url\n${body.take(8000)}\n\n"
                    var all = existing + block
                    if (all.length > 160_000) {
                        val idx = all.indexOf("### ", all.length - 160_000)
                        all = if (idx >= 0) all.substring(idx) else block
                    }
                    file.writeText(all)
                }
            }
        }
    }

    fun saveDomSnapshot(url: String, text: String) {
        runCatching {
            synchronized(RAW_LOCK) {
                val file = File(context.filesDir, "vs_dom.txt")
                val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm:ss"))
                val existing = if (file.exists()) file.readText() else ""
                val block = "=== DOM $stamp | $url ===\n${text.take(15_000)}\n\n"
                var all = existing + block
                if (all.length > 60_000) {
                    val idx = all.indexOf("=== DOM ", all.length - 60_000)
                    all = if (idx >= 0) all.substring(idx) else block
                }
                file.writeText(all)
            }
        }
    }

    fun readRaw(): String = runCatching {
        synchronized(RAW_LOCK) {
            val file = File(context.filesDir, "vs_raw.txt")
            if (file.exists()) file.readText() else ""
        }
    }.getOrDefault("")

    fun readFullDump(): String = runCatching {
        synchronized(RAW_LOCK) {
            val raw = File(context.filesDir, "vs_raw.txt").let { if (it.exists()) it.readText() else "" }
            val dom = File(context.filesDir, "vs_dom.txt").let { if (it.exists()) it.readText() else "" }
            buildString {
                if (raw.isNotBlank()) {
                    append("===== NETWORK JSON =====\n")
                    append(raw)
                    append("\n")
                }
                if (dom.isNotBlank()) {
                    append("===== PAGE DOM TEXT =====\n")
                    append(dom)
                }
            }.ifBlank { "Дамп пустой — открой дневник и нажми «Всё скопировать»." }
        }
    }.getOrDefault("")

    suspend fun markAuthenticated() {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
        updateState { it.copy(isAuthenticated = true, lastSyncTime = stamp) }
    }

    private companion object {
        val RAW_LOCK = Any()
        val SAMPLE_LESSON_IDS = SampleData.lessons.map { it.id }.toSet()
        val SAMPLE_HW_IDS = SampleData.homework.map { it.id }.toSet()
    }
}
