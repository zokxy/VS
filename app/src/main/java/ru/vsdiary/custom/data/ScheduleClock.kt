package ru.vsdiary.custom.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class ActiveLessonStatus(
    val todayLessons: List<LessonItem>,
    val currentLesson: LessonItem?,
    val nextLesson: LessonItem?,
    val minutesLeft: Int,
    val progress: Float,
    val isBreak: Boolean,
    val statusText: String
)

object ScheduleClock {
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

    fun parseTime(str: String): LocalTime? = runCatching {
        LocalTime.parse(str.trim(), timeFmt)
    }.getOrNull()


    fun schoolYearStart(today: LocalDate = LocalDate.now()): LocalDate {
        val yr = if (today.monthValue >= 9) today.year else today.year - 1
        return LocalDate.of(yr, 9, 1)
    }

    fun todayIndex(): Int {
        val dow = LocalDate.now().dayOfWeek
        return if (dow == DayOfWeek.SUNDAY) 1 else dow.value
    }

    /** Уроки на конкретную дату: по полю date, а для старых данных без даты — по дню недели. */
    fun lessonsOn(all: List<LessonItem>, date: LocalDate): List<LessonItem> {
        val iso = date.toString()
        val dow = date.dayOfWeek.value
        val hasDated = all.any { it.date.isNotEmpty() }
        return all.filter { l ->
            when {
                l.date.isNotEmpty() -> l.date == iso
                l.id.startsWith("ls_") -> l.dayOfWeek == dow
                else -> !hasDated && l.dayOfWeek == dow
            }
        }.sortedBy { it.number }
    }

    /** Подпись срока ДЗ и число дней (для сортировки и цвета). */
    fun dueLabel(date: LocalDate, today: LocalDate = LocalDate.now()): Pair<String, Int> {
        val d = ChronoUnit.DAYS.between(today, date).toInt()
        val label = when {
            d == 0 -> "сегодня"
            d == 1 -> "завтра"
            d == -1 -> "вчера"
            d in 2..6 -> "$d дн"
            else -> date.format(DateTimeFormatter.ofPattern("dd.MM"))
        }
        return label to d.coerceIn(0, 60)
    }

    fun evaluate(allLessons: List<LessonItem>, now: LocalTime = LocalTime.now()): ActiveLessonStatus {
        val today = lessonsOn(allLessons, LocalDate.now())
        if (today.isEmpty()) {
            return ActiveLessonStatus(
                todayLessons = emptyList(),
                currentLesson = null,
                nextLesson = null,
                minutesLeft = 0,
                progress = 0f,
                isBreak = false,
                statusText = "Уроков нет"
            )
        }

        for (i in today.indices) {
            val lesson = today[i]
            val start = parseTime(lesson.startTime) ?: continue
            val end = parseTime(lesson.endTime) ?: continue

            if (!now.isBefore(start) && now.isBefore(end)) {
                val total = ChronoUnit.MINUTES.between(start, end).coerceAtLeast(1)
                val left = ChronoUnit.MINUTES.between(now, end).coerceAtLeast(1)
                val elapsed = (total - left).coerceAtLeast(0)
                val next = today.getOrNull(i + 1)
                return ActiveLessonStatus(
                    todayLessons = today,
                    currentLesson = lesson,
                    nextLesson = next,
                    minutesLeft = left.toInt(),
                    progress = elapsed.toFloat() / total.toFloat(),
                    isBreak = false,
                    statusText = "Идёт ${lesson.number} урок · $left мин"
                )
            }

            if (now.isBefore(start)) {
                val until = ChronoUnit.MINUTES.between(now, start).coerceAtLeast(1)
                val prevEnd = today.getOrNull(i - 1)?.let { parseTime(it.endTime) }
                val totalBreak = if (prevEnd != null) {
                    ChronoUnit.MINUTES.between(prevEnd, start).coerceAtLeast(1)
                } else {
                    until.coerceAtLeast(1)
                }
                val prog = if (prevEnd != null) {
                    (totalBreak - until).coerceAtLeast(0).toFloat() / totalBreak.toFloat()
                } else {
                    0.15f
                }
                return ActiveLessonStatus(
                    todayLessons = today,
                    currentLesson = lesson,
                    nextLesson = today.getOrNull(i + 1),
                    minutesLeft = until.toInt(),
                    progress = prog,
                    isBreak = true,
                    statusText = if (i == 0) "До 1 урока · $until мин" else "Перемена · $until мин"
                )
            }
        }

        return ActiveLessonStatus(
            todayLessons = today,
            currentLesson = null,
            nextLesson = null,
            minutesLeft = 0,
            progress = 1f,
            isBreak = false,
            statusText = "Уроки окончены"
        )
    }

    fun isLessonPast(lesson: LessonItem, now: LocalTime = LocalTime.now()): Boolean {
        val end = parseTime(lesson.endTime) ?: return false
        return !now.isBefore(end)
    }
}
