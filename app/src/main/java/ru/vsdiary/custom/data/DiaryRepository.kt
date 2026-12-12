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
import ru.vsdiary.custom.sync.DiaryNotifier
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
                syncLogs = emptyList(),
                endpoints = emptyList()
            )
        }
    }

    suspend fun rememberEndpoint(ep: CapturedEndpoint) {
        updateState { state ->
            val filtered = state.endpoints.filterNot { it.id == ep.id }
            state.copy(endpoints = (listOf(ep) + filtered).take(16))
        }
    }

    suspend fun applySyncedData(
        lessons: List<LessonItem>?,
        homework: List<HomeworkItem>?,
        marks: List<SubjectMarks>?,
        logUrl: String,
        preview: String,
        notifyDiffs: Boolean = false
    ) {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd.MM HH:mm"))
        var diffMarks = emptyList<MarkRecord>()
        var diffHw = emptyList<HomeworkItem>()
        var allowMarkNotif = false
        var allowHwNotif = false

        updateState { state ->
            val hadRealMarks = state.marks.isNotEmpty() && state.marks != SampleData.marks
            val hadRealHw = state.homework.any { !isSampleHomework(it) }
            allowMarkNotif = notifyDiffs && hadRealMarks && state.theme.notifyOnNewMarks
            allowHwNotif = notifyDiffs && hadRealHw && state.theme.notifyOnNewHomework

            val nextLessons = if (!lessons.isNullOrEmpty()) mergeLessons(state.lessons, lessons) else state.lessons
            val nextHw = if (!homework.isNullOrEmpty()) mergeHomework(state.homework, homework) else state.homework
            val nextMarks = if (!marks.isNullOrEmpty()) mergeMarks(state.marks, marks) else state.marks

            if (allowMarkNotif && !marks.isNullOrEmpty()) {
                val oldIds = state.marks.flatMap { sm ->
                    sm.records.map { "${sm.subject.lowercase()}|${it.date}|${it.value}|${it.id}" }
                }.toSet()
                val oldCounts = state.marks.associate { it.subject.lowercase() to it.marks.size }
                val newlyFound = mutableListOf<MarkRecord>()
                for (sm in nextMarks) {
                    val oldC = oldCounts[sm.subject.lowercase()] ?: 0
                    if (sm.marks.size > oldC) {
                        val extra = sm.records.filter {
                            "${sm.subject.lowercase()}|${it.date}|${it.value}|${it.id}" !in oldIds
                        }
                        if (extra.isNotEmpty()) {
                            newlyFound.addAll(extra.take(sm.marks.size - oldC))
                        } else {
                            sm.marks.takeLast(sm.marks.size - oldC).forEachIndexed { i, v ->
                                newlyFound.add(MarkRecord("n_${sm.subject}_$i", sm.subject, v))
                            }
                        }
                    }
                }
                diffMarks = newlyFound
            }

            if (allowHwNotif && !homework.isNullOrEmpty()) {
                val oldKeys = state.homework.map { hwKey(it) }.toSet()
                val today = LocalDate.now()
                diffHw = nextHw.filter { h ->
                    val d = runCatching { LocalDate.parse(h.date) }.getOrNull()
                    hwKey(h) !in oldKeys && (d == null || !d.isBefore(today))
                }
            }

            val newLogs = (listOf(SyncLogEntry(logUrl, stamp, preview.take(300))) + state.syncLogs).take(40)
            state.copy(
                lessons = nextLessons,
                homework = nextHw,
                marks = nextMarks,
                lastSyncTime = stamp,
                isAuthenticated = true,
                syncLogs = newLogs
            )
        }

        if (allowMarkNotif && diffMarks.isNotEmpty()) {
            DiaryNotifier.notifyNewMarks(context, diffMarks)
        }
        if (allowHwNotif && diffHw.isNotEmpty()) {
            DiaryNotifier.notifyNewHomework(context, diffHw)
        }
    }

    private fun isSampleLesson(l: LessonItem): Boolean = SAMPLE_LESSON_IDS.contains(l.id)
    private fun isSampleHomework(h: HomeworkItem): Boolean = SAMPLE_HW_IDS.contains(h.id)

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
            .takeLast(3500)
    }

    private fun hwKey(h: HomeworkItem) =
        "${h.subject.trim().lowercase()}|${h.task.trim().lowercase()}|${h.date}"

    private fun mergeHomework(old: List<HomeworkItem>, new: List<HomeworkItem>): List<HomeworkItem> {
        val realOld = old.filterNot { isSampleHomework(it) }
        val legacyId = Regex("""sync_hw_\d+""")
        val today = LocalDate.now()
        val yearStart = ScheduleClock.schoolYearStart(today)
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
                d.isBefore(yearStart) -> null
                else -> {
                    val (label, left) = ScheduleClock.dueLabel(d, today)
                    h.copy(dueLabel = label, daysLeft = left)
                }
            }
        }.sortedWith(compareBy({ it.completed }, { it.daysLeft }, { it.subject }))
    }

    /**
     * Слияние ВСЕХ оценок без потери прошлых недель:
     * - Датированные оценки (из разных недель дневника) накапливаются по дате и ID.
     * - Сводные оценки (из таблицы четвертей/итогов) дополняют предмет, если их больше.
     */
    private fun mergeMarks(old: List<SubjectMarks>, new: List<SubjectMarks>): List<SubjectMarks> {
        val base = if (old == SampleData.marks) emptyList() else old
        val bySubject = LinkedHashMap<String, SubjectMarks>()
        base.forEach { bySubject[it.subject.trim().lowercase()] = it }

        for (incoming in new) {
            val key = incoming.subject.trim().lowercase()
            val prev = bySubject[key]
            if (prev == null) {
                val recs = incoming.records.ifEmpty {
                    incoming.marks.mapIndexed { i, v ->
                        MarkRecord(id = "sum_${key}_$i", subject = incoming.subject, value = v)
                    }
                }
                bySubject[key] = SubjectMarks(incoming.subject, recs.map { it.value }, recs)
                continue
            }

            val prevRecords = prev.records.ifEmpty {
                prev.marks.mapIndexed { i, v ->
                    MarkRecord(id = "sum_${key}_$i", subject = prev.subject, value = v)
                }
            }
            val incRecords = incoming.records.ifEmpty {
                incoming.marks.mapIndexed { i, v ->
                    MarkRecord(id = "sum_${key}_$i", subject = incoming.subject, value = v)
                }
            }

            val prevHasDated = prevRecords.any { it.date.isNotEmpty() }
            val incHasDated = incRecords.any { it.date.isNotEmpty() }

            val combinedRecords: List<MarkRecord> = when {
                // Обе выборки датированные (недельные/дневниковые) -> объединяем по (id или date+value+period)
                prevHasDated && incHasDated -> {
                    val map = LinkedHashMap<String, MarkRecord>()
                    prevRecords.forEach { map[recordKey(it)] = it }
                    incRecords.forEach { map[recordKey(it)] = it }
                    map.values.sortedBy { it.date.ifEmpty { "9999" } }
                }
                // Пришла сводная таблица (без дат), а раньше были датированные -> оставляем то, где оценок больше,
                // или объединяем периоды, если указаны разные периоды
                prevHasDated && !incHasDated -> {
                    val incPeriods = incRecords.map { it.period }.filter { it.isNotEmpty() }.toSet()
                    if (incPeriods.isNotEmpty()) {
                        val map = LinkedHashMap<String, MarkRecord>()
                        prevRecords.forEach { map[recordKey(it)] = it }
                        incRecords.forEach { map[recordKey(it)] = it }
                        map.values.toList()
                    } else if (incRecords.size > prevRecords.size) {
                        incRecords
                    } else {
                        prevRecords
                    }
                }
                // Пришли датированные поверх старой сводной таблицы
                !prevHasDated && incHasDated -> {
                    if (incRecords.size >= prevRecords.size) incRecords else {
                        // Не теряем сводные, если пришла только 1 неделя — заменяем только когда накопятся или храним оба с разными периодами
                        val map = LinkedHashMap<String, MarkRecord>()
                        prevRecords.forEach { map[recordKey(it)] = it }
                        incRecords.forEach { map[recordKey(it)] = it }
                        if (prevRecords.all { it.period.isEmpty() } && prevRecords.size >= incRecords.size) {
                            prevRecords
                        } else {
                            map.values.toList()
                        }
                    }
                }
                // Обе сводные: объединяем по периодам, либо берём более полную
                else -> {
                    val prevPeriods = prevRecords.map { it.period }.filter { it.isNotEmpty() }.toSet()
                    val incPeriods = incRecords.map { it.period }.filter { it.isNotEmpty() }.toSet()
                    if (prevPeriods.isNotEmpty() && incPeriods.isNotEmpty() && prevPeriods != incPeriods) {
                        val map = LinkedHashMap<String, MarkRecord>()
                        prevRecords.forEach { map[recordKey(it)] = it }
                        incRecords.forEach { map[recordKey(it)] = it }
                        map.values.toList()
                    } else if (incRecords.size >= prevRecords.size) {
                        incRecords
                    } else {
                        prevRecords
                    }
                }
            }

            bySubject[key] = SubjectMarks(
                subject = incoming.subject,
                marks = combinedRecords.map { it.value },
                records = combinedRecords
            )
        }
        return bySubject.values.sortedBy { it.subject }
    }

    private fun recordKey(r: MarkRecord): String =
        if (r.date.isNotEmpty()) "${r.date}|${r.period}|${r.id}|${r.value}"
        else "${r.period}|${r.id}|${r.value}"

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
                    if (all.length > 180_000) {
                        val idx = all.indexOf("### ", all.length - 180_000)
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
            }.ifBlank { "Дамп пустой — открой дневник и нажми «Весь год»." }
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
