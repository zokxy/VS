package ru.vsdiary.custom.sync

import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.HomeworkItem
import ru.vsdiary.custom.data.LessonItem
import ru.vsdiary.custom.data.ScheduleClock
import ru.vsdiary.custom.data.SubjectMarks
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class VsJsBridge(
    private val repo: DiaryRepository,
    private val scope: CoroutineScope,
    private val onScheduleUrl: ((url: String, step: Int, from: Int, to: Int) -> Unit)? = null,
    private val onStatus: (String) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }

    @JavascriptInterface
    fun onNetworkPayload(url: String, body: String) {
        if (body.length < 4) return
        scope.launch(Dispatchers.IO) {
            runCatching { handle(url, body, fromDom = false) }
        }
    }

    @JavascriptInterface
    fun onDomScraped(rawJson: String) {
        if (rawJson.length < 4) return
        scope.launch(Dispatchers.IO) {
            runCatching { handle("dom://vs.belregion.ru", rawJson, fromDom = true) }
        }
    }

    @JavascriptInterface
    fun onDomText(url: String, text: String) {
        if (text.length < 20) return
        scope.launch(Dispatchers.IO) {
            repo.saveDomSnapshot(url, text)
        }
    }

    @JavascriptInterface
    fun onCrawlStatus(msg: String) {
        onStatus(msg)
    }

    @JavascriptInterface
    fun onSessionActive() {
        scope.launch(Dispatchers.IO) {
            repo.markAuthenticated()
            onStatus("Сессия Госуслуг сохранена")
        }
    }

    private suspend fun handle(url: String, body: String, fromDom: Boolean) {
        repo.appendRaw(url, body)

        if (!fromDom && isIgnoredUrl(url)) return

        val root = json.parseToJsonElement(body)
        val urlDate = singleDateIn(url)

        val lessons: List<LessonItem>
        val homework: List<HomeworkItem>
        val marks: List<SubjectMarks>

        if (fromDom && root is JsonObject && root["__domPayload"] != null) {
            lessons = parseDomLessons(root["lessons"] as? JsonArray)
            homework = parseDomHomework(root["homework"] as? JsonArray)
            marks = parseDomMarks(root["marks"] as? JsonArray)
        } else {
            lessons = extractLessons(root, urlDate)
            homework = extractHomework(root, urlDate)
            marks = extractMarks(root, url)
        }

        if (lessons.isEmpty() && homework.isEmpty() && marks.isEmpty()) {
            return
        }

        repo.applySyncedData(
            lessons = lessons.ifEmpty { null },
            homework = homework.ifEmpty { null },
            marks = marks.ifEmpty { null },
            logUrl = url,
            preview = body
        )

        onStatus("Скопировано: ${lessons.size} ур., ${homework.size} ДЗ, ${marks.size} предм.")

        if (!fromDom && lessons.isNotEmpty()) {
            val dates = lessons.map { it.date }.filter { it.isNotEmpty() }.distinct().size
            when {
                dates >= 2 -> onScheduleUrl?.invoke(url, 7, -3, 4)
                dates == 1 -> onScheduleUrl?.invoke(url, 1, -7, 14)
            }
        }
    }

    private fun parseDomLessons(arr: JsonArray?): List<LessonItem> {
        if (arr == null) return emptyList()
        val out = LinkedHashMap<String, LessonItem>()
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val subject = cleanSubject(obj.prim("subject")) ?: continue
            val num = obj.firstInt("number") ?: 1
            val date = parseDate(obj.prim("date"))
            val dow = date?.dayOfWeek?.value ?: obj.firstInt("dayOfWeek") ?: LocalDate.now().dayOfWeek.value
            val dateStr = date?.toString() ?: ""
            val key = "${dateStr.ifEmpty { "d$dow" }}_${num}_${subject.lowercase()}"
            val start = normalizeTime(obj.prim("startTime"), num, isStart = true)
            val end = normalizeTime(obj.prim("endTime"), num, isStart = false)
            val room = obj.prim("room")?.take(10) ?: "—"
            val hw = obj.prim("homework").orEmpty().take(300)
            val mark = obj.prim("mark").orEmpty().take(12)
            out[key] = LessonItem(
                id = "sync_dom_" + Integer.toHexString(key.hashCode()),
                dayOfWeek = dow.coerceIn(1, 7),
                number = num.coerceIn(1, 12),
                subject = subject,
                shortName = shortenSubject(subject),
                room = room,
                startTime = start,
                endTime = end,
                homework = hw,
                mark = mark,
                date = dateStr
            )
        }
        return out.values.sortedWith(compareBy({ it.date }, { it.dayOfWeek }, { it.number }))
    }

    private fun parseDomHomework(arr: JsonArray?): List<HomeworkItem> {
        if (arr == null) return emptyList()
        val today = LocalDate.now()
        val out = LinkedHashMap<String, HomeworkItem>()
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val subject = cleanSubject(obj.prim("subject")) ?: continue
            val task = obj.prim("task")?.trim()?.take(500) ?: continue
            if (task.length < 3) continue
            val due = parseDate(obj.prim("date"))
            val dateStr = due?.toString() ?: ""
            val key = "${subject.lowercase()}|${task.lowercase()}|$dateStr"
            val (label, left) = if (due != null) ScheduleClock.dueLabel(due, today) else ("скоро" to 1)
            out[key] = HomeworkItem(
                id = "sync_hw_" + Integer.toHexString(key.hashCode()),
                subject = subject,
                shortName = subject.take(4),
                task = task,
                dueLabel = label,
                daysLeft = left,
                date = dateStr
            )
        }
        return out.values.toList()
    }

    private fun parseDomMarks(arr: JsonArray?): List<SubjectMarks> {
        if (arr == null) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<Int>>()
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val subject = cleanSubject(obj.prim("subject")) ?: continue
            val marksArr = obj["marks"] as? JsonArray ?: continue
            val nums = marksArr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull() }
                .filter { it in 1..5 }
            if (nums.isNotEmpty()) {
                val existing = grouped[subject]
                if (existing == null || nums.size > existing.size) {
                    grouped[subject] = nums.toMutableList()
                }
            }
        }
        return grouped.map { (s, list) -> SubjectMarks(s, list) }
    }

    private data class Ctx(
        val date: LocalDate?,
        val dow: Int?,
        val subject: String?,
        val weekStart: LocalDate?,
        val parentKey: String?
    ) {
        fun resolvedDate(): LocalDate? {
            if (date != null) return date
            val ws = weekStart ?: return null
            val d = dow ?: return null
            val monday = ws.minusDays((ws.dayOfWeek.value - 1).toLong())
            return monday.plusDays((d - 1).toLong())
        }
    }

    private class Node(val obj: JsonObject, val ctx: Ctx)

    private fun collect(el: JsonElement, ctx: Ctx, out: MutableList<Node>) {
        when (el) {
            is JsonObject -> {
                val ownSubject = cleanSubject(el.firstString(*SUBJECT_KEYS)) ?: ctx.subject
                val own = Ctx(
                    date = el.firstDate(*DATE_KEYS) ?: ctx.date,
                    dow = el.weekday() ?: ctx.dow,
                    subject = ownSubject,
                    weekStart = el.firstDate(*WEEK_START_KEYS) ?: ctx.weekStart,
                    parentKey = ctx.parentKey
                )
                out.add(Node(el, own))
                for ((k, v) in el) {
                    val keyDate = parseDateStrict(k)
                    val childCtx = own.copy(
                        date = keyDate ?: own.date,
                        parentKey = k.lowercase()
                    )
                    collect(v, childCtx, out)
                }
            }
            is JsonArray -> el.forEach { collect(it, ctx, out) }
            else -> Unit
        }
    }

    private fun nodesOf(root: JsonElement, urlDate: LocalDate?): List<Node> {
        val out = mutableListOf<Node>()
        collect(root, Ctx(urlDate, null, null, null, null), out)
        return out
    }

    private fun extractLessons(root: JsonElement, urlDate: LocalDate?): List<LessonItem> {
        val result = LinkedHashMap<String, LessonItem>()
        val perDay = HashMap<String, Int>()

        for (n in nodesOf(root, urlDate)) {
            val obj = n.obj
            val subject = cleanSubject(obj.firstString(*SUBJECT_KEYS)) ?: continue

            val start = obj.firstString("startTime", "beginTime", "timeStart", "timeFrom", "lessonStart", "start_time")
            val end = obj.firstString("endTime", "finishTime", "timeEnd", "timeTo", "lessonEnd", "end_time")
            val hasTime = (start != null && TIME_RE.containsMatchIn(start)) || (end != null && TIME_RE.containsMatchIn(end))
            val lessonNum = obj.firstInt("lessonNumber", "lessonNum", "lessonOrder", "lesson_number", "num", "number")
            val hasExplicitScheduleKey = hasTime ||
                obj.containsKey("lessonNumber") ||
                obj.containsKey("lessonNum") ||
                obj.containsKey("lessonOrder") ||
                obj.containsKey("lesson_number") ||
                obj.containsKey("lessonDate") ||
                obj.containsKey("cabinet") ||
                obj.containsKey("room") ||
                obj.containsKey("roomName") ||
                obj.containsKey("classroom") ||
                obj.containsKey("homework") ||
                obj.containsKey("homeWork") ||
                obj.containsKey("teacher") ||
                obj.containsKey("teacherName")

            if (!hasExplicitScheduleKey) continue

            val date = n.ctx.resolvedDate()
            val dow = date?.dayOfWeek?.value ?: n.ctx.dow ?: continue
            val dayKey = date?.toString() ?: "d$dow"
            val num = lessonNum ?: (((perDay[dayKey] ?: 0) + 1).also { perDay[dayKey] = it })

            val key = "${dayKey}_${num}_${subject.lowercase()}"
            if (result.containsKey(key)) continue

            val room = obj.firstString("room", "cabinet", "roomName", "auditorium", "classroom", "office") ?: "—"
            val hwText = extractHomeworkTextFromObj(obj)
            val mark = obj.markString(allowGenericValue = false) ?: extractMarkListFromObj(obj).firstOrNull()?.toString()

            result[key] = LessonItem(
                id = "sync_" + Integer.toHexString(key.hashCode()),
                dayOfWeek = dow.coerceIn(1, 7),
                number = num.coerceIn(1, 12),
                subject = subject,
                shortName = shortenSubject(subject),
                room = room.take(10),
                startTime = normalizeTime(start, num, isStart = true),
                endTime = normalizeTime(end, num, isStart = false),
                homework = hwText.take(300),
                mark = mark.orEmpty(),
                date = date?.toString() ?: ""
            )
        }
        return result.values.sortedWith(compareBy({ it.date }, { it.dayOfWeek }, { it.number }))
    }

    private fun extractHomework(root: JsonElement, urlDate: LocalDate?): List<HomeworkItem> {
        val result = LinkedHashMap<String, HomeworkItem>()
        val today = LocalDate.now()

        for (n in nodesOf(root, urlDate)) {
            val obj = n.obj
            val subject = cleanSubject(obj.firstString(*SUBJECT_KEYS)) ?: n.ctx.subject ?: continue
            val tasks = extractAllHomeworkTexts(obj, n.ctx.parentKey)
            if (tasks.isEmpty()) continue

            val due = obj.firstDate("deadline", "dueDate", "toDate", "endDate", "dateTo", "date", "lessonDate")
                ?: n.ctx.resolvedDate()
            val dateStr = due?.toString() ?: ""
            val (label, left) = if (due != null) ScheduleClock.dueLabel(due, today) else ("скоро" to 1)

            for (rawTask in tasks) {
                val task = rawTask.trim()
                if (task.length < 3 || isJunkText(task)) continue
                val key = "${subject.lowercase()}|${task.lowercase()}|$dateStr"
                if (result.containsKey(key)) continue
                result[key] = HomeworkItem(
                    id = "sync_hw_" + Integer.toHexString(key.hashCode()),
                    subject = subject,
                    shortName = subject.take(4),
                    task = task.take(500),
                    dueLabel = label,
                    daysLeft = left,
                    date = dateStr
                )
            }
        }
        return result.values.toList()
    }

    private fun extractMarks(root: JsonElement, url: String): List<SubjectMarks> {
        val grouped = LinkedHashMap<String, MutableList<Int>>()
        val urlIsMarks = url.lowercase().let {
            it.contains("mark") || it.contains("grade") || it.contains("diary") ||
                it.contains("journal") || it.contains("progress") || it.contains("report")
        }

        for (n in nodesOf(root, null)) {
            val obj = n.obj
            val subject = cleanSubject(obj.firstString(*SUBJECT_KEYS)) ?: n.ctx.subject ?: continue

            val listFromArrays = extractMarkListFromObj(obj)
            if (listFromArrays.isNotEmpty()) {
                grouped.getOrPut(subject) { mutableListOf() }.addAll(listFromArrays)
                continue
            }

            val allowVal = urlIsMarks || (n.ctx.parentKey != null && n.ctx.parentKey in MARK_ARRAY_KEYS)
            val single = obj.markString(allowGenericValue = allowVal)
            if (single != null) {
                parseMarksFromString(single).forEach { v ->
                    grouped.getOrPut(subject) { mutableListOf() }.add(v)
                }
            }
        }
        return grouped.map { (k, v) -> SubjectMarks(k, v) }.filter { it.marks.isNotEmpty() }
    }

    private fun extractHomeworkTextFromObj(obj: JsonObject): String {
        for (k in HW_KEYS) {
            val v = obj[k] ?: continue
            when (v) {
                is JsonPrimitive -> {
                    val s = v.contentOrNull?.trim()
                    if (!s.isNullOrBlank() && s != "null" && s.length >= 3) return s
                }
                is JsonObject -> {
                    val s = v.firstString("text", "description", "task", "homework", "content", "value", "title")
                    if (!s.isNullOrBlank() && s.length >= 3) return s
                }
                is JsonArray -> {
                    val joined = v.mapNotNull { item ->
                        when (item) {
                            is JsonPrimitive -> item.contentOrNull?.trim()
                            is JsonObject -> item.firstString("text", "description", "task", "homework", "content", "value")
                            else -> null
                        }
                    }.filter { it.length >= 3 && it != "null" }.joinToString("; ")
                    if (joined.isNotBlank()) return joined
                }
            }
        }
        return ""
    }

    private fun extractAllHomeworkTexts(obj: JsonObject, parentKey: String?): List<String> {
        val out = mutableListOf<String>()
        val direct = extractHomeworkTextFromObj(obj)
        if (direct.isNotBlank()) out.add(direct)

        if (parentKey != null && parentKey in HW_CONTAINER_KEYS) {
            val inner = obj.firstString("text", "description", "content", "task", "body")
            if (!inner.isNullOrBlank() && inner.length >= 3) out.add(inner)
        }
        return out.distinct()
    }

    private fun extractMarkListFromObj(obj: JsonObject): List<Int> {
        val out = mutableListOf<Int>()
        for (k in MARK_ARRAY_KEYS) {
            val arr = obj[k] as? JsonArray ?: continue
            for (el in arr) {
                when (el) {
                    is JsonPrimitive -> el.contentOrNull?.let { out.addAll(parseMarksFromString(it)) }
                    is JsonObject -> {
                        val ms = el.markString(allowGenericValue = true)
                        if (ms != null) out.addAll(parseMarksFromString(ms))
                    }
                    else -> Unit
                }
            }
        }
        return out
    }

    private fun parseMarksFromString(raw: String): List<Int> {
        val clean = raw.trim()
        if (MARK_RE.matches(clean)) return listOf(clean.first().digitToInt())
        if (MULTI_MARK_RE.matches(clean)) {
            return Regex("""[1-5]""").findAll(clean).map { it.value.toInt() }.toList()
        }
        return emptyList()
    }

    private fun cleanSubject(raw: String?): String? {
        val s = raw?.trim()?.replace(Regex("""\s+"""), " ") ?: return null
        if (s.length !in 2..65) return null
        if (isJunkText(s)) return null
        if (!s.any { it.isLetter() }) return null
        return s
    }

    private fun isJunkText(s: String): Boolean {
        val low = s.lowercase()
        if (low.startsWith("http://") || low.startsWith("https://")) return true
        return JUNK_PHRASES.any { low == it || (low.length < 30 && low.contains(it)) }
    }

    private fun isIgnoredUrl(url: String): Boolean {
        val low = url.lowercase()
        return IGNORE_URL_PARTS.any { low.contains(it) }
    }

    private fun shortenSubject(subject: String): String =
        if (subject.length > 8) subject.take(6).trimEnd() + "." else subject

    private fun JsonObject.prim(key: String): String? {
        val v = this[key] ?: return null
        return when (v) {
            is JsonPrimitive -> v.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
            is JsonObject -> NAME_KEYS.firstNotNullOfOrNull { nk ->
                (v[nk] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
            }
            else -> null
        }
    }

    private fun JsonObject.firstString(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { prim(it) }

    private fun JsonObject.firstInt(vararg keys: String): Int? =
        keys.firstNotNullOfOrNull { prim(it)?.trim()?.toIntOrNull() }

    private fun JsonObject.firstDate(vararg keys: String): LocalDate? =
        keys.firstNotNullOfOrNull { parseDate(prim(it)) }

    private fun JsonObject.markString(allowGenericValue: Boolean): String? {
        val keys = if (allowGenericValue) MARK_KEYS_WITH_VALUE else MARK_KEYS_STRICT
        for (k in keys) {
            val s = prim(k)?.trim() ?: continue
            if (MARK_RE.matches(s) || MULTI_MARK_RE.matches(s)) return s
        }
        return null
    }

    private fun JsonObject.weekday(): Int? {
        for (k in WEEKDAY_KEYS) {
            val raw = prim(k)?.trim() ?: continue
            raw.toIntOrNull()?.let { n ->
                return when (n) {
                    0 -> 7
                    in 1..7 -> n
                    else -> null
                }
            }
            val s = raw.lowercase()
            val d = when {
                s.startsWith("пн") || s.startsWith("понед") || s.startsWith("mon") -> 1
                s.startsWith("вт") || s.startsWith("tue") -> 2
                s.startsWith("ср") || s.startsWith("wed") -> 3
                s.startsWith("чт") || s.startsWith("четв") || s.startsWith("thu") -> 4
                s.startsWith("пт") || s.startsWith("пятн") || s.startsWith("fri") -> 5
                s.startsWith("сб") || s.startsWith("субб") || s.startsWith("sat") -> 6
                s.startsWith("вс") || s.startsWith("воскр") || s.startsWith("sun") -> 7
                else -> null
            }
            if (d != null) return d
        }
        return null
    }

    private fun parseDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        ISO_RE.find(raw)?.let { m ->
            val d = runCatching {
                LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            }.getOrNull()
            if (d != null && d.year in 2015..2100) return d
        }
        RU_RE.find(raw)?.let { m ->
            val d = runCatching {
                LocalDate.of(m.groupValues[3].toInt(), m.groupValues[2].toInt(), m.groupValues[1].toInt())
            }.getOrNull()
            if (d != null && d.year in 2015..2100) return d
        }
        val t = raw.trim()
        if (t.isNotEmpty() && t.all { it.isDigit() }) {
            val n = t.toLongOrNull() ?: return null
            val ms = when (t.length) {
                13 -> n
                10 -> n * 1000
                else -> return null
            }
            return Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
        }
        return null
    }

    private fun parseDateStrict(k: String): LocalDate? =
        if (ISO_STRICT.matches(k) || RU_STRICT.matches(k)) parseDate(k) else null

    private fun singleDateIn(url: String): LocalDate? {
        val found = (ISO_RE.findAll(url).map { it.value } + RU_RE.findAll(url).map { it.value })
            .mapNotNull { parseDate(it) }
            .distinct()
            .toList()
        return if (found.size == 1) found[0] else null
    }

    private fun normalizeTime(raw: String?, number: Int, isStart: Boolean): String {
        if (!raw.isNullOrBlank()) {
            val m = TIME_RE.find(raw)
            if (m != null) return m.groupValues[1].padStart(2, '0') + ":" + m.groupValues[2]
        }
        val pair = DEFAULT_TIMES.getOrElse(number - 1) { "08:30" to "09:15" }
        return if (isStart) pair.first else pair.second
    }

    companion object {
        private val ISO_RE = Regex("""(\d{4})-(\d{2})-(\d{2})""")
        private val RU_RE = Regex("""(\d{2})\.(\d{2})\.(\d{4})""")
        private val ISO_STRICT = Regex("""^\d{4}-\d{2}-\d{2}$""")
        private val RU_STRICT = Regex("""^\d{2}\.\d{2}\.\d{4}$""")
        private val TIME_RE = Regex("""(\d{1,2}):(\d{2})""")
        private val MARK_RE = Regex("""^[1-5][+-]?$""")
        private val MULTI_MARK_RE = Regex("""^[1-5]([\s,/]+[1-5]){1,4}$""")

        private val NAME_KEYS = listOf("name", "title", "shortName", "fullName", "subjectName", "text", "value")
        private val SUBJECT_KEYS = arrayOf(
            "subjectName", "subject_name", "subject", "discipline", "disciplineName",
            "lessonName", "lesson_name", "predmet", "subjectTitle", "courseName", "studySubject"
        )
        private val DATE_KEYS = arrayOf(
            "date", "lessonDate", "lesson_date", "dayDate", "scheduleDate",
            "startDate", "dateTime", "datetime", "dt"
        )
        private val WEEK_START_KEYS = arrayOf("weekStart", "weekBegin", "startOfWeek", "dateFrom", "dateStart")
        private val WEEKDAY_KEYS = arrayOf("dayOfWeek", "weekDay", "weekday", "dayName", "dayOfWeekName")
        private val MARK_KEYS_STRICT = arrayOf("mark", "markValue", "grade", "gradeValue", "estimate", "score", "ball", "ocenka")
        private val MARK_KEYS_WITH_VALUE = arrayOf("mark", "markValue", "grade", "gradeValue", "estimate", "score", "ball", "ocenka", "value")
        private val MARK_ARRAY_KEYS = setOf("marks", "grades", "estimates", "scores", "assessments", "lessonmarks", "periodmarks", "currentmarks", "finalmarks")
        private val HW_KEYS = arrayOf("homework", "homeWork", "homeworkText", "home_work", "homeTask", "hometask", "taskText", "assignment", "homeworks", "dz")
        private val HW_CONTAINER_KEYS = setOf("homework", "homeworks", "hometask", "hometasks", "tasks", "assignments")

        private val IGNORE_URL_PARTS = listOf(
            "/services", "/news", "/banner", "/notification", "/menu", "/nav",
            "/config", "/settings", "/profile", "/avatar", "/poll", "/survey",
            "/widget", "/feedback", "/help", "/faq", "/auth/", "/esia", "/oauth",
            "gosuslugi.ru", "mc.yandex", "google-analytics", "top-fwz1"
        )

        private val JUNK_PHRASES = listOf(
            "виртуальная школа", "электронный дневник", "главная", "новости", "услуги",
            "сервисы", "меню", "профиль", "настройки", "выход", "войти", "госуслуги",
            "уведомления", "сообщения", "портфолио", "питание", "олимпиады", "кружки",
            "поддержка", "справка", "документы", "отчёты", "отчеты", "личный кабинет",
            "расписание звонков", "показать ещё", "показать еще", "загрузить", "подробнее"
        )

        private val DEFAULT_TIMES = listOf(
            "08:30" to "09:15",
            "09:25" to "10:10",
            "10:25" to "11:10",
            "11:25" to "12:10",
            "12:20" to "13:05",
            "13:15" to "14:00",
            "14:10" to "14:55"
        )

        fun installDocumentStartHook(webView: WebView) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                runCatching {
                    WebViewCompat.addDocumentStartJavaScript(
                        webView,
                        INJECT_HOOK_JS,
                        setOf("*")
                    )
                }
            }
        }

        fun runSweep(webView: WebView?, url: String, step: Int, from: Int, to: Int) {
            val wv = webView ?: return
            val quoted = org.json.JSONObject.quote(url)
            wv.post {
                wv.evaluateJavascript(
                    "window.__vsSweep && window.__vsSweep(" + quoted + "," + step + "," + from + "," + to + ")",
                    null
                )
            }
        }

        fun scrapeNow(webView: WebView?) {
            val wv = webView ?: return
            wv.post {
                wv.evaluateJavascript("window.__vsScrapeNow && window.__vsScrapeNow()", null)
            }
        }

        fun runFullSync(webView: WebView?) {
            val wv = webView ?: return
            wv.post {
                wv.evaluateJavascript("window.__vsFullSync && window.__vsFullSync()", null)
            }
        }

        const val INJECT_HOOK_JS = """
            (function() {
                if (window.__vsDiaryHooked) return;
                window.__vsDiaryHooked = true;
                window.__vsHdr = {};
                window.__vsSwept = {};

                function isSchoolHost() {
                    var h = (location.hostname || '').toLowerCase();
                    return h.indexOf('belregion.ru') !== -1 || h.indexOf('vsopen.ru') !== -1;
                }

                function headersToObj(h) {
                    var o = {};
                    try {
                        if (!h) return o;
                        if (Array.isArray(h)) { h.forEach(function(p) { o[p[0]] = p[1]; }); }
                        else if (typeof h.forEach === 'function') { h.forEach(function(v, k) { o[k] = v; }); }
                        else { for (var k in h) { o[k] = h[k]; } }
                    } catch (e) {}
                    return o;
                }

                function sendJson(url, txt) {
                    try {
                        if (!window.VsBridge || !txt) return;
                        var t = txt.trim();
                        if ((t[0] === '{' || t[0] === '[') && t.length > 4) {
                            window.VsBridge.onNetworkPayload(String(url || location.href), t);
                        }
                    } catch (e) {}
                }

                var origFetch = window.fetch;
                if (origFetch) {
                    window.fetch = async function() {
                        var args = Array.prototype.slice.call(arguments);
                        var hdr0 = {};
                        try { hdr0 = headersToObj((args[1] && args[1].headers) || (args[0] && args[0].headers)); } catch (e) {}
                        var resp = await origFetch.apply(this, args);
                        try {
                            if (isSchoolHost()) {
                                var url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                                window.__vsHdr[url] = hdr0;
                                resp.clone().text().then(function(txt) {
                                    sendJson(url, txt);
                                }).catch(function() {});
                            }
                        } catch (e) {}
                        return resp;
                    };
                }

                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__vsUrl = url || '';
                    this.__vsH = {};
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.setRequestHeader = function(k, v) {
                    try { this.__vsH[k] = v; } catch (e) {}
                    return origSetHeader.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    this.addEventListener('load', function() {
                        try {
                            if (isSchoolHost()) {
                                var txt = this.responseText || '';
                                window.__vsHdr[this.__vsUrl || ''] = this.__vsH || {};
                                sendJson(this.__vsUrl || location.href, txt);
                            }
                        } catch (e) {}
                    });
                    return origSend.apply(this, arguments);
                };

                function pad(n) { return (n < 10 ? '0' : '') + n; }
                var DATE_RE = /(\d{4})-(\d{2})-(\d{2})|(\d{2})\.(\d{2})\.(\d{4})/g;
                function shiftUrl(u, days) {
                    return u.replace(DATE_RE, function(m, y, mo, d, d2, mo2, y2) {
                        var iso = !!y;
                        var dt = iso ? new Date(Date.UTC(+y, +mo - 1, +d)) : new Date(Date.UTC(+y2, +mo2 - 1, +d2));
                        dt.setUTCDate(dt.getUTCDate() + days);
                        var Y = dt.getUTCFullYear(), M = pad(dt.getUTCMonth() + 1), D = pad(dt.getUTCDate());
                        return iso ? (Y + '-' + M + '-' + D) : (D + '.' + M + '.' + Y);
                    });
                }

                window.__vsSweep = function(url, step, from, to) {
                    try {
                        var tpl = url.replace(DATE_RE, 'D');
                        if (tpl === url || window.__vsSwept[tpl]) return;
                        window.__vsSwept[tpl] = true;
                        var hdrs = window.__vsHdr[url] || {};
                        var list = [];
                        for (var k = from; k <= to; k++) { if (k !== 0) list.push(k); }
                        var i = 0;
                        function next() {
                            if (i >= list.length) return;
                            var u = shiftUrl(url, list[i++] * step);
                            try {
                                var p = window.fetch(u, { credentials: 'include', headers: hdrs });
                                if (p && p.catch) p.catch(function() {});
                            } catch (e) {}
                            setTimeout(next, 280);
                        }
                        next();
                    } catch (e) {}
                };

                var MONTHS = {
                    'янв': 1, 'фев': 2, 'мар': 3, 'апр': 4, 'ма': 5, 'июн': 6,
                    'июл': 7, 'авг': 8, 'сен': 9, 'окт': 10, 'ноя': 11, 'дек': 12
                };
                var SUBJECT_HINTS = [
                    'русск', 'литерат', 'алгебр', 'геометр', 'математ', 'информат', 'физик',
                    'хими', 'биолог', 'истори', 'общество', 'географ', 'англ', 'иностран',
                    'немец', 'франц', 'физкульт', 'физическ', 'обж', 'обзр', 'индивид',
                    'проект', 'вероятн', 'статист', 'технолог', 'труд', 'изо', 'музык',
                    'астроном', 'эконом', 'право', 'родн', 'разговор', 'горизонт', 'мхк'
                ];

                function looksLikeSubject(str) {
                    if (!str) return false;
                    var s = str.replace(/\s+/g, ' ').trim();
                    if (s.length < 3 || s.length > 60) return false;
                    var low = s.toLowerCase();
                    for (var i = 0; i < SUBJECT_HINTS.length; i++) {
                        if (low.indexOf(SUBJECT_HINTS[i]) !== -1) return true;
                    }
                    return false;
                }

                function parseRuDateText(txt) {
                    if (!txt) return '';
                    var m1 = txt.match(/(\d{2})\.(\d{2})\.(\d{4})/);
                    if (m1) return m1[3] + '-' + m1[2] + '-' + m1[1];
                    var m2 = txt.match(/(\d{4})-(\d{2})-(\d{2})/);
                    if (m2) return m2[0];
                    var m3 = txt.toLowerCase().match(/(\d{1,2})\s+(янв|фев|мар|апр|ма[йя]|июн|июл|авг|сен|окт|ноя|дек)[а-я]*/);
                    if (m3) {
                        var day = parseInt(m3[1], 10);
                        var mk = m3[2].slice(0, 3);
                        if (mk === 'май' || mk === 'мая') mk = 'ма';
                        var mon = MONTHS[mk];
                        if (mon && day >= 1 && day <= 31) {
                            var now = new Date();
                            var yr = now.getFullYear();
                            if (now.getMonth() >= 8 && mon <= 5) yr += 1;
                            if (now.getMonth() <= 4 && mon >= 9) yr -= 1;
                            return yr + '-' + pad(mon) + '-' + pad(day);
                        }
                    }
                    return '';
                }

                function scrapeNextData() {
                    try {
                        var nd = document.getElementById('__NEXT_DATA__');
                        if (nd && nd.textContent && nd.textContent.length > 20) {
                            sendJson(location.href + '#__NEXT_DATA__', nd.textContent);
                        }
                    } catch (e) {}
                }

                function scrapeDomData() {
                    var lessons = [];
                    var homework = [];
                    var marksMap = {};

                    function addMarks(subj, list) {
                        if (!subj || !list || !list.length) return;
                        var key = subj.trim();
                        if (!marksMap[key] || list.length > marksMap[key].length) {
                            marksMap[key] = list;
                        }
                    }

                    // 1. Tables (оценки, итоги, расписание таблицей)
                    var tables = document.querySelectorAll('table');
                    tables.forEach(function(tbl) {
                        var rows = tbl.querySelectorAll('tr');
                        rows.forEach(function(tr) {
                            var cells = Array.prototype.slice.call(tr.querySelectorAll('td, th'))
                                .map(function(c) { return (c.innerText || '').replace(/\s+/g, ' ').trim(); })
                                .filter(function(s) { return s.length > 0; });
                            if (cells.length < 2) return;

                            var subjIdx = -1;
                            for (var c = 0; c < Math.min(cells.length, 3); c++) {
                                if (looksLikeSubject(cells[c])) { subjIdx = c; break; }
                            }
                            if (subjIdx === -1) return;
                            var subj = cells[subjIdx];

                            var foundMarks = [];
                            for (var j = subjIdx + 1; j < cells.length; j++) {
                                var cell = cells[j];
                                if (/^\d+[.,]\d{1,2}$/.test(cell)) continue; // средний балл
                                var tokens = cell.split(/[\s,;/]+/);
                                var cellMarks = [];
                                var allLookMark = tokens.length > 0 && tokens.every(function(tok) {
                                    return /^[1-5][+-]?$/.test(tok) || /^(н|б|от|уп|п)$/i.test(tok);
                                });
                                if (allLookMark) {
                                    tokens.forEach(function(tok) {
                                        if (/^[1-5]/.test(tok)) cellMarks.push(parseInt(tok[0], 10));
                                    });
                                }
                                if (cellMarks.length) foundMarks = foundMarks.concat(cellMarks);
                            }
                            if (foundMarks.length >= 1) {
                                addMarks(subj, foundMarks);
                            }
                        });
                    });

                    // 2. Visible text line-by-line parser (работает для любых React-карточек/списков!)
                    var rawText = (document.body && document.body.innerText) ? document.body.innerText : '';
                    if (window.VsBridge && rawText.length > 20) {
                        window.VsBridge.onDomText(location.href, rawText.slice(0, 15000));
                    }

                    var lines = rawText.split(/\r?\n/).map(function(l) { return l.replace(/\s+/g, ' ').trim(); }).filter(Boolean);
                    var curDate = parseRuDateText(location.href);
                    var curNum = 0;

                    for (var idx = 0; idx < lines.length; idx++) {
                        var line = lines[idx];
                        var dt = parseRuDateText(line);
                        if (dt && line.length < 45) {
                            curDate = dt;
                            curNum = 0;
                            continue;
                        }

                        var timeMatch = line.match(/(\d{1,2}:\d{2})\s*[-–—]\s*(\d{1,2}:\d{2})/);
                        var numSubjMatch = line.match(/^(\d{1,2})[.)]\s+(.+)$/);

                        var subj = '';
                        var num = 0;
                        var startT = timeMatch ? timeMatch[1] : '';
                        var endT = timeMatch ? timeMatch[2] : '';

                        if (numSubjMatch && looksLikeSubject(numSubjMatch[2])) {
                            num = parseInt(numSubjMatch[1], 10);
                            subj = numSubjMatch[2];
                        } else if (looksLikeSubject(line)) {
                            subj = line;
                        }

                        if (!subj) continue;

                        // Check surrounding lines for time, room, homework, marks
                        var room = '';
                        var hw = '';
                        var rowMarks = [];
                        var prevLine = idx > 0 ? lines[idx - 1] : '';
                        if (!startT) {
                            var pm = prevLine.match(/(\d{1,2}:\d{2})\s*[-–—]\s*(\d{1,2}:\d{2})/);
                            if (pm) { startT = pm[1]; endT = pm[2]; }
                        }
                        if (!num) {
                            var pn = prevLine.match(/^(\d{1,2})[.)]?$/);
                            if (pn) num = parseInt(pn[1], 10);
                        }

                        for (var look = 1; look <= 5 && idx + look < lines.length; look++) {
                            var nxt = lines[idx + look];
                            if (parseRuDateText(nxt) && nxt.length < 45) break;
                            if (looksLikeSubject(nxt) && look >= 2) break;
                            if (/^(\d{1,2})[.)]\s+/.test(nxt)) break;

                            var tm = nxt.match(/(\d{1,2}:\d{2})\s*[-–—]\s*(\d{1,2}:\d{2})/);
                            if (tm && !startT) { startT = tm[1]; endT = tm[2]; continue; }

                            var rm = nxt.match(/(?:каб\.?|к\.?|ауд\.?)\s*([0-9а-яa-z/-]{1,8})/i);
                            if (rm && !room) { room = rm[1]; continue; }

                            if (/^[1-5]([+-]?)(?:\s+[1-5][+-]?)*$/.test(nxt) && nxt.length <= 20) {
                                nxt.split(/\s+/).forEach(function(tok) {
                                    if (/^[1-5]/.test(tok)) rowMarks.push(parseInt(tok[0], 10));
                                });
                                continue;
                            }

                            var hwM = nxt.match(/^(?:д\/?з|домашнее задание|задание)\s*:?\s*(.+)$/i);
                            if (hwM && hwM[1].length >= 3) {
                                hw = hwM[1];
                                continue;
                            }
                            if (!hw && nxt.length >= 12 && !/^\d+[.,]\d+$/.test(nxt) &&
                                !/(?:урок|перемена|средний балл|итоговая|четверть|полугодие)/i.test(nxt)) {
                                hw = nxt;
                            }
                        }

                        if (rowMarks.length > 0) {
                            addMarks(subj, rowMarks);
                        }

                        if (startT || num > 0 || curDate) {
                            curNum = num > 0 ? num : (curNum + 1);
                            if (curNum <= 10) {
                                lessons.push({
                                    subject: subj,
                                    number: curNum,
                                    date: curDate,
                                    startTime: startT,
                                    endTime: endT,
                                    room: room || '—',
                                    homework: hw,
                                    mark: rowMarks.length ? String(rowMarks[0]) : ''
                                });
                            }
                        }

                        if (hw && hw.length >= 4) {
                            homework.push({
                                subject: subj,
                                task: hw,
                                date: curDate
                            });
                        }
                    }

                    var marksArr = Object.keys(marksMap).map(function(k) {
                        return { subject: k, marks: marksMap[k] };
                    });

                    if (lessons.length || homework.length || marksArr.length) {
                        var payload = JSON.stringify({
                            __domPayload: true,
                            url: location.href,
                            lessons: lessons,
                            homework: homework,
                            marks: marksArr
                        });
                        if (window.VsBridge) window.VsBridge.onDomScraped(payload);
                    }
                }

                window.__vsScrapeNow = function() {
                    if (!isSchoolHost()) return;
                    scrapeNextData();
                    scrapeDomData();
                };

                window.__vsFullSync = function() {
                    if (!isSchoolHost()) return;
                    if (window.__vsCrawling) return;
                    window.__vsCrawling = true;

                    function report(s) {
                        try { if (window.VsBridge) window.VsBridge.onCrawlStatus(s); } catch (e) {}
                    }

                    report('Сканирую текущую страницу...');
                    window.__vsScrapeNow();

                    // If we are on /services hub, auto-click into Электронный дневник
                    if (location.pathname.indexOf('/services') !== -1) {
                        var links = Array.prototype.slice.call(document.querySelectorAll('a, button'));
                        for (var i = 0; i < links.length; i++) {
                            var t = (links[i].innerText || '').toLowerCase();
                            var hr = (links[i].getAttribute('href') || '').toLowerCase();
                            if (hr.indexOf('diary') !== -1 || t.indexOf('дневник') !== -1) {
                                report('Открываю дневник...');
                                links[i].click();
                                window.__vsCrawling = false;
                                setTimeout(function() { window.__vsFullSync(); }, 3000);
                                return;
                            }
                        }
                    }

                    // Collect navigation tabs/links on the diary page (Дневник, Оценки, Итоги, ДЗ, Расписание)
                    var keywords = ['оценк', 'итог', 'успеваем', 'домашн', 'дз', 'расписан', 'дневник'];
                    var targets = [];
                    var seenText = {};
                    var els = document.querySelectorAll('a, button, [role="tab"]');
                    els.forEach(function(el) {
                        var txt = (el.innerText || '').replace(/\s+/g, ' ').trim();
                        var low = txt.toLowerCase();
                        if (!txt || txt.length > 32 || seenText[low]) return;
                        for (var k = 0; k < keywords.length; k++) {
                            if (low.indexOf(keywords[k]) !== -1) {
                                seenText[low] = true;
                                targets.push({ el: el, label: txt });
                                break;
                            }
                        }
                    });

                    var step = 0;
                    function visitNext() {
                        if (step >= targets.length) {
                            window.__vsScrapeNow();
                            report('Полная синхронизация завершена');
                            window.__vsCrawling = false;
                            return;
                        }
                        var item = targets[step++];
                        try {
                            report('Копирую раздел: ' + item.label + '...');
                            item.el.click();
                        } catch (e) {}
                        setTimeout(function() {
                            window.__vsScrapeNow();
                            setTimeout(visitNext, 600);
                        }, 2200);
                    }

                    if (targets.length > 0) {
                        setTimeout(visitNext, 800);
                    } else {
                        report('Страница скопирована');
                        window.__vsCrawling = false;
                    }
                };

                // Auto-scrape on SPA route changes & DOM settles
                var scrapeTimer = null;
                function scheduleScrape(ms) {
                    if (!isSchoolHost()) return;
                    if (scrapeTimer) clearTimeout(scrapeTimer);
                    scrapeTimer = setTimeout(function() {
                        window.__vsScrapeNow();
                    }, ms || 1800);
                }

                ['pushState', 'replaceState'].forEach(function(fn) {
                    var orig = history[fn];
                    if (orig) {
                        history[fn] = function() {
                            var r = orig.apply(this, arguments);
                            scheduleScrape(2000);
                            return r;
                        };
                    }
                });
                window.addEventListener('popstate', function() { scheduleScrape(1800); });
                window.addEventListener('load', function() {
                    scheduleScrape(1600);
                    setTimeout(function() { window.__vsScrapeNow(); }, 4000);
                });

                if (isSchoolHost() && location.pathname.indexOf('login') === -1 && location.pathname.indexOf('/auth') === -1) {
                    if (window.VsBridge) window.VsBridge.onSessionActive();
                }
            })();
        """
    }
}
