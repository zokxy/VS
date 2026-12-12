package ru.vsdiary.custom.data

import kotlinx.serialization.Serializable

@Serializable
enum class AppStyle {
    NOTHING_DOT,
    MATERIAL_3,
    AMOLED_NEON
}

@Serializable
enum class WidgetStyle {
    SPLIT_CLASSIC,
    DOT_COMPACT
}

@Serializable
data class ThemeConfig(
    val style: AppStyle = AppStyle.NOTHING_DOT,
    val accentHex: Long = 0xFFFF2E5B,
    val useDynamicColor: Boolean = false,
    val pureBlackBg: Boolean = true,
    val widgetStyle: WidgetStyle = WidgetStyle.SPLIT_CLASSIC,
    val widgetAlpha: Float = 0.96f,
    val widgetCornerDp: Int = 24,
    val showRoomNumbers: Boolean = true,
    val liveSyncEnabled: Boolean = true,
    val liveSyncIntervalSec: Int = 60,
    val notifyOnNewMarks: Boolean = true,
    val notifyOnNewHomework: Boolean = true
)

@Serializable
data class LessonItem(
    val id: String,
    val dayOfWeek: Int,
    val number: Int,
    val subject: String,
    val shortName: String,
    val room: String,
    val startTime: String,
    val endTime: String,
    val iconKey: String = "book",
    val homework: String = "",
    val mark: String = "",
    val date: String = ""
)

@Serializable
data class HomeworkItem(
    val id: String,
    val subject: String,
    val shortName: String,
    val task: String,
    val dueLabel: String,
    val daysLeft: Int,
    val completed: Boolean = false,
    val date: String = ""
)

@Serializable
data class MarkRecord(
    val id: String,
    val subject: String,
    val value: Int,
    val date: String = "",
    val period: String = "",
    val reason: String = ""
)

@Serializable
data class SubjectMarks(
    val subject: String,
    val marks: List<Int>,
    val records: List<MarkRecord> = emptyList()
) {
    val average: Double
        get() = if (marks.isEmpty()) 0.0 else marks.average()
}

@Serializable
data class CapturedEndpoint(
    val id: String,
    val method: String = "GET",
    val url: String,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
    val kind: String = "MIXED",
    val hasDate: Boolean = false
)

@Serializable
data class SyncLogEntry(
    val url: String,
    val timestamp: String,
    val preview: String
)

@Serializable
data class DiaryState(
    val lessons: List<LessonItem> = SampleData.lessons,
    val homework: List<HomeworkItem> = SampleData.homework,
    val marks: List<SubjectMarks> = SampleData.marks,
    val theme: ThemeConfig = ThemeConfig(),
    val lastSyncTime: String = "Не синхронизировано",
    val isAuthenticated: Boolean = false,
    val syncLogs: List<SyncLogEntry> = emptyList(),
    val endpoints: List<CapturedEndpoint> = emptyList()
)

object SampleData {
    val lessons = listOf(
        LessonItem("m1", 1, 1, "Русский язык", "Рус.яз", "4", "08:30", "09:15", "pen"),
        LessonItem("m2", 1, 2, "Математика", "Матем.", "25", "09:25", "10:10", "calc"),
        LessonItem("m3", 1, 3, "Иностранный язык", "Ин.яз", "26", "10:25", "11:10", "lang"),
        LessonItem("m4", 1, 4, "Литература", "Лит-ра", "4", "11:25", "12:10", "book"),
        LessonItem("m5", 1, 5, "История", "Истор.", "8", "12:20", "13:05", "history"),
        LessonItem("m6", 1, 6, "Горизонты", "Гориз.", "4", "13:15", "14:00", "compass"),
        LessonItem("m7", 1, 7, "ИЗО (м)", "ИЗО (м)", "6", "14:10", "14:55", "art"),

        LessonItem("t1", 2, 1, "Физика", "Физика", "14", "08:30", "09:15", "atom"),
        LessonItem("t2", 2, 2, "Алгебра", "Алгебра", "25", "09:25", "10:10", "calc"),
        LessonItem("t3", 2, 3, "Информатика", "Информ.", "31", "10:25", "11:10", "code"),
        LessonItem("t4", 2, 4, "Информатика", "Информ.", "31", "11:25", "12:10", "code"),
        LessonItem("t5", 2, 5, "Химия", "Химия", "19", "12:20", "13:05", "chem"),
        LessonItem("t6", 2, 6, "Геометрия", "Геом.", "25", "13:15", "14:00", "calc"),

        LessonItem("w1", 3, 1, "Литература", "Лит-ра", "4", "08:30", "09:15", "book"),
        LessonItem("w2", 3, 2, "Русский язык", "Рус.яз", "4", "09:25", "10:10", "pen"),
        LessonItem("w3", 3, 3, "Физика", "Физика", "14", "10:25", "11:10", "atom"),
        LessonItem("w4", 3, 4, "Алгебра", "Алгебра", "25", "11:25", "12:10", "calc"),
        LessonItem("w5", 3, 5, "Английский язык", "Англ.", "26", "12:20", "13:05", "lang"),
        LessonItem("w6", 3, 6, "История", "Истор.", "8", "13:15", "14:00", "history"),

        LessonItem("th1", 4, 1, "Геометрия", "Геом.", "25", "08:30", "09:15", "calc"),
        LessonItem("th2", 4, 2, "Информатика", "Информ.", "31", "09:25", "10:10", "code"),
        LessonItem("th3", 4, 3, "Физика", "Физика", "14", "10:25", "11:10", "atom"),
        LessonItem("th4", 4, 4, "Химия", "Химия", "19", "11:25", "12:10", "chem"),
        LessonItem("th5", 4, 5, "Обществознание", "Обществ.", "8", "12:20", "13:05", "history"),

        LessonItem("f1", 5, 1, "Алгебра", "Алгебра", "25", "08:30", "09:15", "calc"),
        LessonItem("f2", 5, 2, "Русский язык", "Рус.яз", "4", "09:25", "10:10", "pen"),
        LessonItem("f3", 5, 3, "Литература", "Лит-ра", "4", "10:25", "11:10", "book"),
        LessonItem("f4", 5, 4, "Английский язык", "Англ.", "26", "11:25", "12:10", "lang"),
        LessonItem("f5", 5, 5, "Физкультура", "Физ-ра", "С/З", "12:20", "13:05", "sport"),

        LessonItem("s1", 6, 1, "Информатика", "Информ.", "31", "09:00", "09:45", "code"),
        LessonItem("s2", 6, 2, "Физика", "Физика", "14", "09:55", "10:40", "atom"),
        LessonItem("s3", 6, 3, "Алгебра", "Алгебра", "25", "10:50", "11:35", "calc")
    )

    val homework = listOf(
        HomeworkItem("h1", "Физика", "Физ", "Задачи §24 №1-4, выучить формулы МКТ", "сегодня", 0),
        HomeworkItem("h2", "Алгебра", "Алг", "Номера 412, 415 (а, б) в тетради", "завтра", 1),
        HomeworkItem("h3", "Геометрия", "Гео", "Доказать теорему о трёх перпендикулярах", "завтра", 1),
        HomeworkItem("h4", "Литература", "Лит", "Прочитать главы 3-5, выписать цитаты", "1 дн", 1),
        HomeworkItem("h5", "Английский язык", "Англ", "Workbook p. 42 ex. 1-3", "завтра", 1),
        HomeworkItem("h6", "Русский язык", "Рус", "Упр. 188, подготовка к сочинению", "2 дн", 2),
        HomeworkItem("h7", "Химия", "Хим", "Цепочка превращений алканов", "1 дн", 1),
        HomeworkItem("h8", "Информатика", "Инф", "Задание ЕГЭ №14 на Python", "2 дн", 2)
    )

    val marks = listOf(
        SubjectMarks("Информатика", listOf(5, 5, 5, 5)),
        SubjectMarks("Физика", listOf(5, 4, 5, 5, 4)),
        SubjectMarks("Алгебра", listOf(4, 5, 4, 5)),
        SubjectMarks("Геометрия", listOf(5, 4, 4)),
        SubjectMarks("Русский язык", listOf(4, 4, 5, 4)),
        SubjectMarks("Литература", listOf(5, 5, 4)),
        SubjectMarks("Химия", listOf(4, 5, 4)),
        SubjectMarks("История", listOf(5, 4, 5)),
        SubjectMarks("Английский язык", listOf(5, 5, 4, 5))
    )
}
