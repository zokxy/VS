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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.HomeworkItem
import ru.vsdiary.custom.data.LessonItem
import ru.vsdiary.custom.data.SubjectMarks

class VsJsBridge(
    private val repo: DiaryRepository,
    private val scope: CoroutineScope,
    private val onStatus: (String) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }

    @JavascriptInterface
    fun onNetworkPayload(url: String, body: String) {
        if (body.length < 4) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val root = json.parseToJsonElement(body)
                val parsedLessons = extractLessons(root)
                val parsedHomework = extractHomework(root)
                val parsedMarks = extractMarks(root)

                repo.applySyncedData(
                    lessons = parsedLessons.ifEmpty { null },
                    homework = parsedHomework.ifEmpty { null },
                    marks = parsedMarks.ifEmpty { null },
                    logUrl = url,
                    preview = body
                )

                if (parsedLessons.isNotEmpty() || parsedHomework.isNotEmpty() || parsedMarks.isNotEmpty()) {
                    onStatus("Синхронизировано: ${parsedLessons.size} ур., ${parsedHomework.size} ДЗ, ${parsedMarks.size} оц.")
                }
            }
        }
    }

    @JavascriptInterface
    fun onDomScraped(rawJson: String) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val root = json.parseToJsonElement(rawJson)
                val parsedLessons = extractLessons(root)
                val parsedHomework = extractHomework(root)
                val parsedMarks = extractMarks(root)
                repo.applySyncedData(
                    lessons = parsedLessons.ifEmpty { null },
                    homework = parsedHomework.ifEmpty { null },
                    marks = parsedMarks.ifEmpty { null },
                    logUrl = "dom://vs.belregion.ru",
                    preview = rawJson
                )
                onStatus("Страница считана")
            }
        }
    }

    @JavascriptInterface
    fun onSessionActive() {
        scope.launch(Dispatchers.IO) {
            repo.markAuthenticated()
            onStatus("Сессия Госуслуг сохранена")
        }
    }

    private fun extractLessons(element: JsonElement): List<LessonItem> {
        val result = mutableListOf<LessonItem>()
        val objects = collectObjects(element)
        var counter = 1
        for (obj in objects) {
            val subject = obj.firstString("subjectName", "subject", "discipline", "lessonName", "title")
            val start = obj.firstString("startTime", "beginTime", "timeStart", "start")
            val end = obj.firstString("endTime", "finishTime", "timeEnd", "end")
            if (subject != null && subject.length in 2..60 && (start != null || obj.containsKey("lessonNumber") || obj.containsKey("number"))) {
                val num = obj.firstInt("lessonNumber", "number", "order", "num") ?: counter
                val room = obj.firstString("room", "cabinet", "roomName", "auditorium") ?: "—"
                val day = obj.firstInt("dayOfWeek", "weekDay", "day") ?: 1
                val short = if (subject.length > 7) subject.take(5) + "." else subject
                result.add(
                    LessonItem(
                        id = "sync_${day}_${num}_${counter}",
                        dayOfWeek = day.coerceIn(1, 6),
                        number = num.coerceIn(1, 10),
                        subject = subject,
                        shortName = short,
                        room = room.take(8),
                        startTime = normalizeTime(start, num, isStart = true),
                        endTime = normalizeTime(end, num, isStart = false)
                    )
                )
                counter++
            }
        }
        return result.distinctBy { "${it.dayOfWeek}_${it.number}" }.sortedWith(compareBy({ it.dayOfWeek }, { it.number }))
    }

    private fun extractHomework(element: JsonElement): List<HomeworkItem> {
        val result = mutableListOf<HomeworkItem>()
        val objects = collectObjects(element)
        var idx = 1
        for (obj in objects) {
            val task = obj.firstString("homework", "homeWork", "task", "assignment", "description")
            val subject = obj.firstString("subjectName", "subject", "discipline")
            if (!task.isNullOrBlank() && !subject.isNullOrBlank() && task.length > 2) {
                result.add(
                    HomeworkItem(
                        id = "sync_hw_${idx++}",
                        subject = subject,
                        shortName = subject.take(4),
                        task = task,
                        dueLabel = "скоро",
                        daysLeft = 1
                    )
                )
            }
        }
        return result.distinctBy { "${it.subject}_${it.task}" }
    }

    private fun extractMarks(element: JsonElement): List<SubjectMarks> {
        val grouped = linkedMapOf<String, MutableList<Int>>()
        val objects = collectObjects(element)
        for (obj in objects) {
            val subject = obj.firstString("subjectName", "subject", "discipline") ?: continue
            val markVal = obj.firstInt("mark", "grade", "value", "score")
            if (markVal != null && markVal in 1..5) {
                grouped.getOrPut(subject) { mutableListOf() }.add(markVal)
            }
        }
        return grouped.map { (k, v) -> SubjectMarks(k, v) }
    }

    private fun collectObjects(el: JsonElement, out: MutableList<JsonObject> = mutableListOf()): List<JsonObject> {
        when (el) {
            is JsonObject -> {
                out.add(el)
                el.values.forEach { collectObjects(it, out) }
            }
            is JsonArray -> el.forEach { collectObjects(it, out) }
            else -> Unit
        }
        return out
    }

    private fun JsonObject.firstString(vararg keys: String): String? {
        for (k in keys) {
            val v = this[k]?.jsonPrimitive?.contentOrNull
            if (!v.isNullOrBlank() && v != "null") return v
        }
        return null
    }

    private fun JsonObject.firstInt(vararg keys: String): Int? {
        for (k in keys) {
            val v = this[k]?.jsonPrimitive?.intOrNull
            if (v != null) return v
        }
        return null
    }

    private fun normalizeTime(raw: String?, number: Int, isStart: Boolean): String {
        if (!raw.isNullOrBlank()) {
            val match = Regex("""(\d{2}:\d{2})""").find(raw)
            if (match != null) return match.groupValues[1]
        }
        val defaults = listOf(
            "08:30" to "09:15",
            "09:25" to "10:10",
            "10:25" to "11:10",
            "11:25" to "12:10",
            "12:20" to "13:05",
            "13:15" to "14:00",
            "14:10" to "14:55"
        )
        val pair = defaults.getOrElse(number - 1) { "08:30" to "09:15" }
        return if (isStart) pair.first else pair.second
    }

    companion object {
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

        const val INJECT_HOOK_JS = """
            (function() {
                if (window.__vsDiaryHooked) return;
                window.__vsDiaryHooked = true;

                const origFetch = window.fetch;
                window.fetch = async function(...args) {
                    const resp = await origFetch.apply(this, args);
                    try {
                        const url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                        const ct = resp.headers.get('content-type') || '';
                        if (ct.includes('json') && (url.includes('belregion') || url.includes('vsopen') || url.startsWith('/'))) {
                            resp.clone().text().then(txt => {
                                if (window.VsBridge) window.VsBridge.onNetworkPayload(url, txt);
                            }).catch(() => {});
                        }
                    } catch (e) {}
                    return resp;
                };

                const origOpen = XMLHttpRequest.prototype.open;
                const origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__vsUrl = url || '';
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    this.addEventListener('load', function() {
                        try {
                            const txt = this.responseText || '';
                            if (txt.trim().startsWith('{') || txt.trim().startsWith('[')) {
                                if (window.VsBridge) window.VsBridge.onNetworkPayload(this.__vsUrl || '', txt);
                            }
                        } catch (e) {}
                    });
                    return origSend.apply(this, arguments);
                };

                if (location.hostname.includes('vs.belregion.ru') && !location.pathname.includes('login')) {
                    if (window.VsBridge) window.VsBridge.onSessionActive();
                }
            })();
        """
    }
}
