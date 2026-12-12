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
import ru.vsdiary.custom.data.CapturedEndpoint
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.HomeworkItem
import ru.vsdiary.custom.data.LessonItem
import ru.vsdiary.custom.data.MarkRecord
import ru.vsdiary.custom.data.ScheduleClock
import ru.vsdiary.custom.data.SubjectMarks
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

class VsJsBridge(
    private val repo: DiaryRepository,
    private val scope: CoroutineScope,
    private val onScheduleRequest: ((url: String, method: String, body: String, step: Int, from: Int, to: Int) -> Unit)? = null,
    private val notifyDiffs: Boolean = false,
    private val onStatus: (String) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }

    @JavascriptInterface
    fun onNetworkPayloadEx(method: String, url: String, reqBody: String, headersJson: String, respBody: String) {
        if (respBody.length < 4) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val hdrs = parseHeadersMap(headersJson)
                handle(
                    url = url,
                    body = respBody,
                    fromDom = false,
                    method = method.ifBlank { "GET" },
                    reqBody = reqBody,
                    reqHeaders = hdrs,
                    notifyDiffs = notifyDiffs
                )
            }
        }
    }

    @JavascriptInterface
    fun onNetworkPayload(url: String, body: String) {
        onNetworkPayloadEx("GET", url, "", "{}", body)
    }

    @JavascriptInterface
    fun onDomScraped(rawJson: String) {
        if (rawJson.length < 4) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                handle(
                    url = "dom://vs.belregion.ru",
                    body = rawJson,
                    fromDom = true,
                    method = "GET",
                    reqBody = "",
                    reqHeaders = emptyMap(),
                    notifyDiffs = notifyDiffs
                )
            }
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

    suspend fun processExternalPayload(
        url: String,
        body: String,
        notifyDiffs: Boolean
    ): Boolean {
        return runCatching {
            handle(
                url = url,
                body = body,
                fromDom = false,
                method = "GET",
                reqBody = "",
                reqHeaders = emptyMap(),
                notifyDiffs = notifyDiffs,
                allowLearn = false
            )
        }.getOrDefault(false)
    }

    private fun parseHeadersMap(raw: String): Map<String, String> {
        if (raw.length < 2) return emptyMap()
        return runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject ?: return emptyMap()
            val out = LinkedHashMap<String, String>()
            for ((k, v) in obj) {
                val low = k.lowercase()
                if (low == "cookie" || low == "host" || low == "content-length") continue
                val str = (v as? JsonPrimitive)?.contentOrNull ?: continue
                if (str.isNotBlank()) out[k] = str
            }
            out
        }.getOrDefault(emptyMap())
    }

    private suspend fun handle(
        url: String,
        body: String,
        fromDom: Boolean,
        method: String,
        reqBody: String,
        reqHeaders: Map<String, String>,
        notifyDiffs: Boolean,
        allowLearn: Boolean = true
    ): Boolean {
        repo.appendRaw("$method $url" + if (reqBody.isNotBlank()) " [BODY: ${reqBody.take(180)}]" else "", body)

        if (!fromDom && isIgnoredUrl(url)) return false

        val root = json.parseToJsonElement(body)
        val urlDate = singleDateIn(url) ?: singleDateIn(reqBody)

        val lessons: List<LessonItem>
        val homework: List<HomeworkItem>
        val marks: List<SubjectMarks>

        if (fromDom && root is JsonObject && root["__domPayload"] != null) {
            val periodTag = root.prim("period").orEmpty()
            lessons = parseDomLessons(root["lessons"] as? JsonArray)
            homework = parseDomHomework(root["homework"] as? JsonArray)
            marks = parseDomMarks(root["marks"] as? JsonArray, periodTag)
        } else {
            lessons = extractLessons(root, urlDate)
            homework = extractHomework(root, urlDate)
            marks = extractMarks(root, url, urlDate)
        }

        if (lessons.isEmpty() && homework.isEmpty() && marks.isEmpty()) {
            return false
        }

        // Learn reusable API endpoints for fast DirectApiSync & full-year sweep!
        if (!fromDom && allowLearn && url.startsWith("http")) {
            val kind = when {
                lessons.isNotEmpty() && marks.isNotEmpty() -> "MIXED"
                lessons.isNotEmpty() -> "SCHEDULE"
                marks.isNotEmpty() -> "MARKS"
                else -> "HOMEWORK"
            }
            val hasDate = DATE_ANY_RE.containsMatchIn(url) || DATE_ANY_RE.containsMatchIn(reqBody)
            val normId = (method + "_" + url.replace(DATE_ANY_RE, "D").replace(Regex("""\d+"""), "#") +
                "_" + reqBody.replace(DATE_ANY_RE, "D").take(80)).hashCode().toString()
            repo.rememberEndpoint(
                CapturedEndpoint(
                    id = normId,
                    method = method.uppercase(),
                    url = url,
                    body = reqBody.take(2000),
                    headers = reqHeaders,
                    kind = kind,
                    hasDate = hasDate
                )
            )
        }

        repo.applySyncedData(
            lessons = lessons.ifEmpty { null },
            homework = homework.ifEmpty { null },
            marks = marks.ifEmpty { null },
            logUrl = url,
            preview = body,
            notifyDiffs = notifyDiffs
        )

        val totalMarksCount = marks.sumOf { it.marks.size }
        onStatus("Скопировано: ${lessons.size} ур., ${homework.size} ДЗ, $totalMarksCount оц.")

        // Sweep full academic year from Sept 1 to +4 weeks ahead!
        if (!fromDom && allowLearn && (lessons.isNotEmpty() || marks.isNotEmpty())) {
            val hasDate = DATE_ANY_RE.containsMatchIn(url) || DATE_ANY_RE.containsMatchIn(reqBody)
            if (hasDate) {
                val today = LocalDate.now()
                val yearStart = ScheduleClock.schoolYearStart(today)
                val weeksBack = ChronoUnit.WEEKS.between(yearStart, today).toInt().coerceIn(4, 42)
                val dates = lessons.map { it.date }.filter { it.isNotEmpty() }.distinct().size
                when {
                    dates >= 2 -> onScheduleRequest?.invoke(url, method, reqBody, 7, -weeksBack, 4)
                    dates == 1 -> onScheduleRequest?.invoke(url, method, reqBody, 1, -(weeksBack * 7).coerceAtMost(90), 21)
                    marks.isNotEmpty() -> onScheduleRequest?.invoke(url, method, reqBody, 7, -weeksBack, 2)
                }
            }
        }
        return true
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

    private fun parseDomMarks(arr: JsonArray?, periodTag: String): List<SubjectMarks> {
        if (arr == null) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<MarkRecord>>()
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val subject = cleanSubject(obj.prim("subject")) ?: continue
            val dateStr = parseDate(obj.prim("date"))?.toString() ?: ""
            val per = obj.prim("period")?.ifBlank { periodTag } ?: periodTag
            val marksArr = obj["marks"] as? JsonArray ?: continue
            val list = grouped.getOrPut(subject) { mutableListOf() }
            marksArr.forEachIndexed { idx, mEl ->
                val num = (mEl as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()
                if (num != null && num in 1..5) {
                    val recId = if (dateStr.isNotEmpty()) "dom_${dateStr}_$idx" else "dom_${per}_$idx"
                    list.add(
                        MarkRecord(
                            id = recId,
                            subject = subject,
                            value = num,
                            date = dateStr,
                            period = per
                        )
                    )
                }
            }
        }
        return grouped.map { (s, recs) -> SubjectMarks(s, recs.map { it.value }, recs) }
    }

    private data class Ctx(
        val date: LocalDate?,
        val dow: Int?,
        val subject: String?,
        val weekStart: LocalDate?,
        val parentKey: String?,
        val period: String?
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
                val ownPeriod = el.firstString(*PERIOD_KEYS)?.take(32) ?: ctx.period
                val own = Ctx(
                    date = el.firstDate(*DATE_KEYS) ?: ctx.date,
                    dow = el.weekday() ?: ctx.dow,
                    subject = ownSubject,
                    weekStart = el.firstDate(*WEEK_START_KEYS) ?: ctx.weekStart,
                    parentKey = ctx.parentKey,
                    period = ownPeriod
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
        collect(root, Ctx(urlDate, null, null, null, null, null), out)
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
            val mark = obj.markString(allowGenericValue = false) ?: extractMarkRecordsFromObj(obj, subject, date?.toString().orEmpty(), n.ctx.period.orEmpty()).firstOrNull()?.value?.toString()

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

    private fun extractMarks(root: JsonElement, url: String, urlDate: LocalDate?): List<SubjectMarks> {
        val grouped = LinkedHashMap<String, LinkedHashMap<String, MarkRecord>>()
        val urlIsMarks = url.lowercase().let {
            it.contains("mark") || it.contains("grade") || it.contains("diary") ||
                it.contains("journal") || it.contains("progress") || it.contains("report") ||
                it.contains("result") || it.contains("rating") || it.contains("period")
        }

        var seq = 0
        for (n in nodesOf(root, urlDate)) {
            val obj = n.obj
            val subject = cleanSubject(obj.firstString(*SUBJECT_KEYS)) ?: n.ctx.subject ?: continue
            val dateStr = (obj.firstDate(*DATE_KEYS) ?: n.ctx.resolvedDate())?.toString() ?: ""
            val period = n.ctx.period.orEmpty()
            val reason = obj.firstString("comment", "reason", "workType", "controlForm", "lessonTheme", "theme", "typeName")
                .orEmpty().take(80)

            val fromArrays = extractMarkRecordsFromObj(obj, subject, dateStr, period)
            if (fromArrays.isNotEmpty()) {
                val map = grouped.getOrPut(subject) { LinkedHashMap() }
                for (rec in fromArrays) {
                    val k = "${rec.date}|${rec.period}|${rec.id}|${rec.value}"
                    map[k] = rec
                }
                continue
            }

            val allowVal = urlIsMarks || (n.ctx.parentKey != null && n.ctx.parentKey in MARK_ARRAY_KEYS)
            val single = obj.markString(allowGenericValue = allowVal)
            if (single != null) {
                val objId = obj.firstString("id", "markId", "lessonId", "uuid") ?: "${dateStr}_${seq++}"
                val map = grouped.getOrPut(subject) { LinkedHashMap() }
                parseMarksFromString(single).forEachIndexed { idx, v ->
                    val rec = MarkRecord(
                        id = "${objId}_$idx",
                        subject = subject,
                        value = v,
                        date = dateStr,
                        period = period,
                        reason = reason
                    )
                    val k = "${rec.date}|${rec.period}|${rec.id}|${rec.value}"
                    map[k] = rec
                }
            }
        }
        return grouped.map { (subj, map) ->
            val recs = map.values.sortedBy { it.date.ifEmpty { "9999" } }
            SubjectMarks(subj, recs.map { it.value }, recs)
        }.filter { it.marks.isNotEmpty() }
    }

    private fun extractMarkRecordsFromObj(
        obj: JsonObject,
        subject: String,
        fallbackDate: String,
        fallbackPeriod: String
    ): List<MarkRecord> {
        val out = mutableListOf<MarkRecord>()
        for (k in MARK_ARRAY_KEYS) {
            val arr = obj[k] as? JsonArray ?: continue
            arr.forEachIndexed { idx, el ->
                when (el) {
                    is JsonPrimitive -> el.contentOrNull?.let { raw ->
                        parseMarksFromString(raw).forEachIndexed { subIdx, v ->
                            out.add(
                                MarkRecord(
                                    id = "${k}_${fallbackDate}_${idx}_$subIdx",
                                    subject = subject,
                                    value = v,
                                    date = fallbackDate,
                                    period = fallbackPeriod
                                )
                            )
                        }
                    }
                    is JsonObject -> {
                        val ms = el.markString(allowGenericValue = true)
                        if (ms != null) {
                            val d = el.firstDate(*DATE_KEYS)?.toString() ?: fallbackDate
                            val per = el.firstString(*PERIOD_KEYS)?.take(32) ?: fallbackPeriod
                            val rsn = el.firstString("comment", "reason", "workType", "controlForm", "typeName").orEmpty().take(80)
                            val id = el.firstString("id", "markId", "lessonId") ?: "${k}_${d}_$idx"
                            parseMarksFromString(ms).forEachIndexed { subIdx, v ->
                                out.add(
                                    MarkRecord(
                                        id = "${id}_$subIdx",
                                        subject = subject,
                                        value = v,
                                        date = d,
                                        period = per,
                                        reason = rsn
                                    )
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
        return out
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

    private fun singleDateIn(text: String): LocalDate? {
        if (text.isBlank()) return null
        val found = (ISO_RE.findAll(text).map { it.value } + RU_RE.findAll(text).map { it.value })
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
        private val DATE_ANY_RE = Regex("""\d{4}-\d{2}-\d{2}|\d{2}\.\d{2}\.\d{4}""")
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
        private val PERIOD_KEYS = arrayOf("periodName", "period", "quarter", "termName", "term", "semester", "attestationPeriod")
        private val DATE_KEYS = arrayOf(
            "date", "lessonDate", "lesson_date", "dayDate", "scheduleDate", "markDate",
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

        fun runSweep(webView: WebView?, url: String, method: String, reqBody: String, step: Int, from: Int, to: Int) {
            val wv = webView ?: return
            val qUrl = org.json.JSONObject.quote(url)
            val qMethod = org.json.JSONObject.quote(method)
            val qBody = org.json.JSONObject.quote(reqBody)
            wv.post {
                wv.evaluateJavascript(
                    "window.__vsSweep && window.__vsSweep(" + qUrl + "," + qMethod + "," + qBody + "," + step + "," + from + "," + to + ")",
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

        fun runFullYearSync(webView: WebView?) {
            val wv = webView ?: return
            wv.post {
                wv.evaluateJavascript("window.__vsFullYearSync && window.__vsFullYearSync()", null)
            }
        }

        const val INJECT_HOOK_JS = """
            (function() {
                if (window.__vsDiaryHooked) return;
                window.__vsDiaryHooked = true;
                window.__vsHdr = {};
                window.__vsSwept = {};
                window.__vsApiHit = false;

                function isSchoolHost() {
                    var h = (location.hostname || '').toLowerCase();
                    return h.indexOf('belregion.ru') !== -1 || h.indexOf('vsopen.ru') !== -1;
                }

                function resolveUrl(u) {
                    try { return new URL(String(u || ''), location.href).href; } catch (e) { return String(u || ''); }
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

                function sendJson(method, url, reqBody, hdrs, txt) {
                    try {
                        if (!window.VsBridge || !txt) return;
                        var t = txt.trim();
                        if ((t[0] === '{' || t[0] === '[') && t.length > 4) {
                            var abs = resolveUrl(url);
                            window.__vsApiHit = true;
                            window.VsBridge.onNetworkPayloadEx(
                                String(method || 'GET'),
                                abs,
                                String(reqBody || ''),
                                JSON.stringify(hdrs || {}),
                                t
                            );
                        }
                    } catch (e) {}
                }

                var origFetch = window.fetch;
                if (origFetch) {
                    window.fetch = async function() {
                        var args = Array.prototype.slice.call(arguments);
                        var url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                        var init = args[1] || {};
                        var method = (init.method || (args[0] && args[0].method) || 'GET').toUpperCase();
                        var reqBody = '';
                        try {
                            if (typeof init.body === 'string') reqBody = init.body;
                        } catch (e) {}
                        var hdr0 = {};
                        try { hdr0 = headersToObj(init.headers || (args[0] && args[0].headers)); } catch (e) {}
                        var resp = await origFetch.apply(this, args);
                        try {
                            if (isSchoolHost()) {
                                var abs = resolveUrl(url);
                                window.__vsHdr[abs] = hdr0;
                                resp.clone().text().then(function(txt) {
                                    sendJson(method, abs, reqBody, hdr0, txt);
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
                    this.__vsMethod = (method || 'GET').toUpperCase();
                    this.__vsUrl = resolveUrl(url || '');
                    this.__vsH = {};
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.setRequestHeader = function(k, v) {
                    try { this.__vsH[k] = v; } catch (e) {}
                    return origSetHeader.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function(bodyArg) {
                    var reqBody = (typeof bodyArg === 'string') ? bodyArg : '';
                    this.addEventListener('load', function() {
                        try {
                            if (isSchoolHost()) {
                                var txt = this.responseText || '';
                                window.__vsHdr[this.__vsUrl || ''] = this.__vsH || {};
                                sendJson(this.__vsMethod || 'GET', this.__vsUrl || location.href, reqBody, this.__vsH || {}, txt);
                            }
                        } catch (e) {}
                    });
                    return origSend.apply(this, arguments);
                };

                function pad(n) { return (n < 10 ? '0' : '') + n; }
                var DATE_RE = /(\d{4})-(\d{2})-(\d{2})|(\d{2})\.(\d{2})\.(\d{4})/g;
                function shiftDates(str, days) {
                    if (!str) return str;
                    return str.replace(DATE_RE, function(m, y, mo, d, d2, mo2, y2) {
                        var iso = !!y;
                        var dt = iso ? new Date(Date.UTC(+y, +mo - 1, +d)) : new Date(Date.UTC(+y2, +mo2 - 1, +d2));
                        dt.setUTCDate(dt.getUTCDate() + days);
                        var Y = dt.getUTCFullYear(), M = pad(dt.getUTCMonth() + 1), D = pad(dt.getUTCDate());
                        return iso ? (Y + '-' + M + '-' + D) : (D + '.' + M + '.' + Y);
                    });
                }

                window.__vsSweep = function(url, method, reqBody, step, from, to) {
                    try {
                        var tpl = (method || 'GET') + '|' + url.replace(DATE_RE, 'D') + '|' + (reqBody || '').replace(DATE_RE, 'D');
                        if (tpl === ((method || 'GET') + '|' + url + '|' + (reqBody || ''))) return;
                        if (window.__vsSwept[tpl]) return;
                        window.__vsSwept[tpl] = true;

                        var hdrs = window.__vsHdr[url] || {};
                        var list = [];
                        for (var k = from; k <= to; k++) { if (k !== 0) list.push(k); }
                        var i = 0;
                        var total = list.length;

                        function next() {
                            if (i >= total) {
                                try { if (window.VsBridge) window.VsBridge.onCrawlStatus('Загружен весь год (' + total + ' пер.)'); } catch (e) {}
                                return;
                            }
                            var shift = list[i++] * step;
                            var u2 = shiftDates(url, shift);
                            var b2 = shiftDates(reqBody || '', shift);
                            try {
                                if (window.VsBridge && (i % 3 === 1 || i === total)) {
                                    window.VsBridge.onCrawlStatus('Загружаю прошлые недели: ' + i + '/' + total + '...');
                                }
                                var opts = { method: method || 'GET', credentials: 'include', headers: hdrs };
                                if (b2 && (method === 'POST' || method === 'PUT')) opts.body = b2;
                                var p = window.fetch(u2, opts);
                                if (p && p.catch) p.catch(function() {});
                            } catch (e) {}
                            setTimeout(next, 210);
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

                function detectActivePeriod() {
                    var els = document.querySelectorAll('[aria-selected="true"], .active, select option:checked');
                    for (var i = 0; i < els.length; i++) {
                        var t = (els[i].innerText || els[i].textContent || '').trim();
                        if (/(четверт|полугод|триместр|модуль|год)/i.test(t) && t.length < 30) return t;
                    }
                    return '';
                }

                function scrapeNextData() {
                    try {
                        var nd = document.getElementById('__NEXT_DATA__');
                        if (nd && nd.textContent && nd.textContent.length > 20) {
                            sendJson('GET', location.href + '#__NEXT_DATA__', '', {}, nd.textContent);
                        }
                    } catch (e) {}
                }

                function scrapeDomData() {
                    var lessons = [];
                    var homework = [];
                    var marksList = [];
                    var periodLabel = detectActivePeriod();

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
                                if (/^\d+[.,]\d{1,2}$/.test(cell)) continue;
                                var tokens = cell.split(/[\s,;/]+/);
                                var cellMarks = [];
                                var allLookMark = tokens.length > 0 && tokens.every(function(tok) {
                                    return /^[1-5][+-]?$/.test(tok) || /^(н|б|от|уп|п|н\/а)$/i.test(tok);
                                });
                                if (allLookMark) {
                                    tokens.forEach(function(tok) {
                                        if (/^[1-5]/.test(tok)) cellMarks.push(parseInt(tok[0], 10));
                                    });
                                }
                                if (cellMarks.length) foundMarks = foundMarks.concat(cellMarks);
                            }
                            if (foundMarks.length >= 1) {
                                marksList.push({ subject: subj, marks: foundMarks, date: '', period: periodLabel });
                            }
                        });
                    });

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

                            if (/^[1-5]([+-]?)(?:\s+[1-5][+-]?)*$/.test(nxt) && nxt.length <= 24) {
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
                            marksList.push({ subject: subj, marks: rowMarks, date: curDate, period: periodLabel });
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

                    if (lessons.length || homework.length || marksList.length) {
                        var payload = JSON.stringify({
                            __domPayload: true,
                            url: location.href,
                            period: periodLabel,
                            lessons: lessons,
                            homework: homework,
                            marks: marksList
                        });
                        if (window.VsBridge) window.VsBridge.onDomScraped(payload);
                    }
                }

                window.__vsScrapeNow = function() {
                    if (!isSchoolHost()) return;
                    scrapeNextData();
                    scrapeDomData();
                };

                function sleep(ms) { return new Promise(function(r) { setTimeout(r, ms); }); }

                function findPrevWeekButton() {
                    var btns = document.querySelectorAll('button, a');
                    for (var i = 0; i < btns.length; i++) {
                        var b = btns[i];
                        var aria = (b.getAttribute('aria-label') || b.getAttribute('title') || '').toLowerCase();
                        var txt = (b.innerText || '').trim().toLowerCase();
                        if (aria.indexOf('пред') !== -1 || aria.indexOf('назад') !== -1 || aria.indexOf('prev') !== -1 ||
                            txt === '<' || txt === '←' || txt === '‹' || txt.indexOf('пред. нед') !== -1) {
                            return b;
                        }
                    }
                    return null;
                }

                async function switchAllPeriodsOnPage(report) {
                    // 1. Native <select> dropdowns for quarters/semesters
                    var selects = document.querySelectorAll('select');
                    for (var s = 0; s < selects.length; s++) {
                        var sel = selects[s];
                        var opts = sel.options || [];
                        var isPeriod = false;
                        for (var o = 0; o < opts.length; o++) {
                            if (/(четверт|полугод|триместр|год|период)/i.test(opts[o].text || '')) { isPeriod = true; break; }
                        }
                        if (!isPeriod) continue;
                        for (var o2 = 0; o2 < opts.length; o2++) {
                            sel.selectedIndex = o2;
                            sel.dispatchEvent(new Event('change', { bubbles: true }));
                            report('Период: ' + (opts[o2].text || '').trim());
                            await sleep(1400);
                            window.__vsScrapeNow();
                        }
                    }

                    // 2. Period tabs/buttons (1 четверть, 2 четверть, 1 полугодие, Год...)
                    var periodBtns = [];
                    var seen = {};
                    document.querySelectorAll('button, [role="tab"], a').forEach(function(el) {
                        var t = (el.innerText || '').replace(/\s+/g, ' ').trim();
                        if (t.length > 0 && t.length <= 24 && !seen[t.toLowerCase()] &&
                            /((1|2|3|4|i|ii|iii|iv)\s*(четв|полугод|трим|мод)|итогов|все оценки|за год)/i.test(t)) {
                            seen[t.toLowerCase()] = true;
                            periodBtns.push({ el: el, label: t });
                        }
                    });
                    for (var p = 0; p < periodBtns.length; p++) {
                        try {
                            report('Период: ' + periodBtns[p].label);
                            periodBtns[p].el.click();
                        } catch (e) {}
                        await sleep(1600);
                        window.__vsScrapeNow();
                    }
                }

                window.__vsFullYearSync = async function() {
                    if (!isSchoolHost()) return;
                    if (window.__vsCrawling) return;
                    window.__vsCrawling = true;

                    function report(s) {
                        try { if (window.VsBridge) window.VsBridge.onCrawlStatus(s); } catch (e) {}
                    }

                    try {
                        report('Сканирую текущую страницу...');
                        window.__vsScrapeNow();

                        // If on /services hub, open Электронный дневник
                        if (location.pathname.indexOf('/services') !== -1) {
                            var links = document.querySelectorAll('a, button');
                            for (var i = 0; i < links.length; i++) {
                                var t = (links[i].innerText || '').toLowerCase();
                                var hr = (links[i].getAttribute('href') || '').toLowerCase();
                                if (hr.indexOf('diary') !== -1 || t.indexOf('дневник') !== -1) {
                                    report('Открываю дневник...');
                                    links[i].click();
                                    await sleep(3000);
                                    window.__vsScrapeNow();
                                    break;
                                }
                            }
                        }

                        // Visit all main sections: Оценки, Итоги, ДЗ, Расписание, Дневник
                        var keywords = ['оценк', 'итог', 'успеваем', 'домашн', 'дз', 'расписан', 'дневник'];
                        var targets = [];
                        var seenText = {};
                        document.querySelectorAll('a, button, [role="tab"]').forEach(function(el) {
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

                        for (var tIdx = 0; tIdx < targets.length; tIdx++) {
                            var item = targets[tIdx];
                            try {
                                report('Раздел: ' + item.label + '...');
                                item.el.click();
                            } catch (e) {}
                            await sleep(2000);
                            window.__vsScrapeNow();
                            await switchAllPeriodsOnPage(report);
                        }

                        // If API sweep wasn't triggered automatically via URL/body dates, walk past weeks via UI buttons!
                        if (Object.keys(window.__vsSwept).length === 0) {
                            for (var w = 1; w <= 14; w++) {
                                var prevBtn = findPrevWeekButton();
                                if (!prevBtn || prevBtn.disabled) break;
                                report('Листаю прошлые недели: -' + w + '...');
                                prevBtn.click();
                                await sleep(1300);
                                window.__vsScrapeNow();
                            }
                        }

                        report('Полная синхронизация за год завершена');
                    } catch (e) {
                        report('Синхронизация завершена');
                    } finally {
                        window.__vsCrawling = false;
                    }
                };

                var scrapeTimer = null;
                function scheduleScrape(ms) {
                    if (!isSchoolHost()) return;
                    if (scrapeTimer) clearTimeout(scrapeTimer);
                    scrapeTimer = setTimeout(function() {
                        window.__vsScrapeNow();
                    }, ms || 1600);
                }

                ['pushState', 'replaceState'].forEach(function(fn) {
                    var orig = history[fn];
                    if (orig) {
                        history[fn] = function() {
                            var r = orig.apply(this, arguments);
                            scheduleScrape(1800);
                            return r;
                        };
                    }
                });
                window.addEventListener('popstate', function() { scheduleScrape(1600); });
                window.addEventListener('load', function() {
                    scheduleScrape(1500);
                    setTimeout(function() { window.__vsScrapeNow(); }, 3800);
                });

                if (isSchoolHost() && location.pathname.indexOf('login') === -1 && location.pathname.indexOf('/auth') === -1) {
                    if (window.VsBridge) window.VsBridge.onSessionActive();
                }
            })();
        """
    }
}
