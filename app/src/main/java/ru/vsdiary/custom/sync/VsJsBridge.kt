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
    /** Вызывается, когда пришло расписание с датой в адресе: (url, шаг в днях, от, до) — для подгрузки других недель. */
    private val onScheduleUrl: ((url: String, step: Int, from: Int, to: Int) -> Unit)? = null,
    private val onStatus: (String) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }

    @JavascriptInterface
    fun onNetworkPayload(url: String, body: String) {
        if (body.length < 4) return
        scope.launch(Dispatchers.IO) {
            runCatching { handle(url, body) }
        }
    }

    @JavascriptInterface
    fun onDomScraped(rawJson: String) {
        scope.launch(Dispatchers.IO) {
            runCatching { handle("dom://vs.belregion.ru", rawJson) }
        }
    }

    @JavascriptInterface
    fun onSessionActive() {
        scope.launch(Dispatchers.IO) {
            repo.markAuthenticated()
            onStatus("Сессия Госуслуг сохранена")
        }
    }

    private suspend fun handle(url: String, body: String) {
        repo.appendRaw(url, body)
        val root = json.parseToJsonElement(body)
        val urlDate = singleDateIn(url)
        val lessons = extractLessons(root, urlDate)
        val homework = extractHomework(root, urlDate)
        val marks = extractMarks(root)

        repo.applySyncedData(
            lessons = lessons.ifEmpty { null },
            homework = homework.ifEmpty { null },
            marks = marks.ifEmpty { null },
            logUrl = url,
            preview = body
        )

        if (lessons.isNotEmpty() || homework.isNotEmpty() || marks.isNotEmpty()) {
            onStatus("Синхронизировано: ${lessons.size} ур., ${homework.size} ДЗ, ${marks.size} предм. с оценками")
        }

        if (lessons.isNotEmpty()) {
            val dates = lessons.map { it.date }.filter { it.isNotEmpty() }.distinct().size
            when {
                dates >= 2 -> onScheduleUrl?.invoke(url, 7, -4, 8)
                dates == 1 -> onScheduleUrl?.invoke(url, 1, -7, 21)
            }
        }
    }

    // ---------------------------------------------------------------- разбор JSON

    private data class Ctx(
        val date: LocalDate?,
        val dow: Int?,
        val subject: String?,
        val weekStart: LocalDate?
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
                val own = Ctx(
                    date = el.firstDate(*DATE_KEYS) ?: ctx.date,
                    dow = el.weekday() ?: ctx.dow,
                    subject = el.firstString(*CTX_SUBJECT_KEYS) ?: ctx.subject,
                    weekStart = el.firstDate(*WEEK_START_KEYS) ?: ctx.weekStart
                )
                out.add(Node(el, own))
                for ((k, v) in el) {
                    val keyDate = parseDateStrict(k)
                    collect(v, if (keyDate != null) own.copy(date = keyDate) else own, out)
                }
            }
            is JsonArray -> el.forEach { collect(it, ctx, out) }
            else -> Unit
        }
    }

    private fun nodesOf(root: JsonElement, urlDate: LocalDate?): List<Node> {
        val out = mutableListOf<Node>()
        collect(root, Ctx(urlDate, null, null, null), out)
        return out
    }

    private fun extractLessons(root: JsonElement, urlDate: LocalDate?): List<LessonItem> {
        val result = LinkedHashMap<String, LessonItem>()
        val perDay = HashMap<String, Int>()

        for (n in nodesOf(root, urlDate)) {
            val obj = n.obj
            val subject = obj.firstString("subjectName", "subject", "discipline", "lessonName", "title") ?: continue
            if (subject.length !in 2..60) continue

            val start = obj.firstString("startTime", "beginTime", "timeStart", "start", "timeFrom", "from")
            val hasTime = start != null && TIME_RE.containsMatchIn(start)
            val numKey = obj.firstInt("lessonNumber", "number", "order", "num", "lessonNum", "position")
            val mark = obj.markString()
            if (!(hasTime || (numKey != null && mark == null))) continue

            val date = n.ctx.resolvedDate()
            val dow = date?.dayOfWeek?.value ?: n.ctx.dow ?: continue
            val dayKey = date?.toString() ?: "d$dow"
            val num = numKey ?: (((perDay[dayKey] ?: 0) + 1).also { perDay[dayKey] = it })

            val key = "${dayKey}_${num}_$subject"
            if (result.containsKey(key)) continue

            val end = obj.firstString("endTime", "finishTime", "timeEnd", "end", "timeTo", "to")
            val room = obj.firstString("room", "cabinet", "roomName", "auditorium", "classroom", "office") ?: "—"
            val short = if (subject.length > 7) subject.take(5) + "." else subject

            result[key] = LessonItem(
                id = "sync_" + Integer.toHexString(key.hashCode()),
                dayOfWeek = dow,
                number = num.coerceIn(1, 12),
                subject = subject,
                shortName = short,
                room = room.take(8),
                startTime = normalizeTime(start, num, isStart = true),
                endTime = normalizeTime(end, num, isStart = false),
                homework = obj.firstString(*LESSON_HW_KEYS).orEmpty().take(300),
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
            val task = obj.firstString(*HW_KEYS) ?: continue
            if (task.length <= 2) continue
            val subject = n.ctx.subject ?: continue

            val due = obj.firstDate("deadline", "dueDate", "toDate", "endDate", "dateTo") ?: n.ctx.resolvedDate()
            val dateStr = due?.toString() ?: ""
            val key = "$subject|$task|$dateStr"
            if (result.containsKey(key)) continue

            val (label, left) = if (due != null) ScheduleClock.dueLabel(due, today) else ("скоро" to 1)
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
        return result.values.toList()
    }

    private fun extractMarks(root: JsonElement): List<SubjectMarks> {
        val grouped = linkedMapOf<String, MutableList<Int>>()
        for (n in nodesOf(root, null)) {
            val subject = n.ctx.subject ?: continue
            val m = n.obj.markString() ?: continue
            val value = m.first().digitToInt()
            grouped.getOrPut(subject) { mutableListOf() }.add(value)
        }
        return grouped.map { (k, v) -> SubjectMarks(k, v) }
    }

    // ---------------------------------------------------------------- помощники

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

    private fun JsonObject.markString(): String? {
        for (k in MARK_KEYS) {
            val s = prim(k)?.trim() ?: continue
            if (MARK_RE.matches(s)) return s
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

        private val NAME_KEYS = listOf("name", "title", "shortName", "fullName", "subjectName", "text", "value")
        private val DATE_KEYS = arrayOf(
            "date", "lessonDate", "dayDate", "scheduleDate", "day",
            "startDate", "start", "startTime", "beginTime", "dateTime", "datetime", "dt"
        )
        private val WEEK_START_KEYS = arrayOf("weekStart", "weekBegin", "startOfWeek", "dateFrom", "dateStart")
        private val WEEKDAY_KEYS = arrayOf("dayOfWeek", "weekDay", "weekday", "dayName", "dayOfWeekName")
        private val CTX_SUBJECT_KEYS = arrayOf("subjectName", "subject", "discipline")
        private val MARK_KEYS = arrayOf("mark", "grade", "score", "estimate", "markValue", "value")
        private val LESSON_HW_KEYS = arrayOf("homework", "homeWork", "homeworkText", "task", "assignment")
        private val HW_KEYS = arrayOf("homework", "homeWork", "homeworkText", "task", "assignment", "description")

        private val DEFAULT_TIMES = listOf(
            "08:30" to "09:15",
            "09:25" to "10:10",
            "10:25" to "11:10",
            "11:25" to "12:10",
            "12:20" to "13:05",
            "13:15" to "14:00",
            "14:10" to "14:55"
        )

        /** Ставит перехватчик ДО загрузки скриптов страницы, чтобы не пропускать первые запросы. */
        fun installDocumentStartHook(webView: WebView) {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    INJECT_HOOK_JS,
                    setOf("https://vs.belregion.ru")
                )
            }
        }

        /** Просит страницу повторить найденный запрос расписания для соседних недель/дней. */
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

        const val INJECT_HOOK_JS = """
            (function() {
                if (window.__vsDiaryHooked) return;
                window.__vsDiaryHooked = true;
                window.__vsHdr = {};
                window.__vsSwept = {};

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

                const origFetch = window.fetch;
                window.fetch = async function(...args) {
                    var hdr0 = {};
                    try { hdr0 = headersToObj((args[1] && args[1].headers) || (args[0] && args[0].headers)); } catch (e) {}
                    const resp = await origFetch.apply(this, args);
                    try {
                        const url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                        const ct = resp.headers.get('content-type') || '';
                        if (ct.includes('json') && (url.includes('belregion') || url.includes('vsopen') || url.startsWith('/'))) {
                            window.__vsHdr[url] = hdr0;
                            resp.clone().text().then(txt => {
                                if (window.VsBridge) window.VsBridge.onNetworkPayload(url, txt);
                            }).catch(() => {});
                        }
                    } catch (e) {}
                    return resp;
                };

                const origOpen = XMLHttpRequest.prototype.open;
                const origSend = XMLHttpRequest.prototype.send;
                const origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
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
                            const txt = this.responseText || '';
                            if (txt.trim().startsWith('{') || txt.trim().startsWith('[')) {
                                window.__vsHdr[this.__vsUrl || ''] = this.__vsH || {};
                                if (window.VsBridge) window.VsBridge.onNetworkPayload(this.__vsUrl || '', txt);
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
                        if (tpl === url) return;
                        if (window.__vsSwept[tpl]) return;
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
                            setTimeout(next, 300);
                        }
                        next();
                    } catch (e) {}
                };

                if (location.hostname.includes('vs.belregion.ru') && !location.pathname.includes('login')) {
                    if (window.VsBridge) window.VsBridge.onSessionActive();
                }
            })();
        """
    }
}
