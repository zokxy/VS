package ru.vsdiary.custom.sync

import android.content.Context
import android.webkit.CookieManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import ru.vsdiary.custom.data.CapturedEndpoint
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.ScheduleClock
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object DirectApiSync {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val DATE_RE = Regex("""(\d{4})-(\d{2})-(\d{2})|(\d{2})\.(\d{2})\.(\d{4})""")

    private val permissiveSslContext: SSLContext by lazy {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        SSLContext.getInstance("TLS").apply { init(null, tm, SecureRandom()) }
    }

    /**
     * Мгновенный опрос сохранённых API-эндпоинтов напрямую через HttpURLConnection с куками WebView.
     * Работает за ~0.5–1.5 сек без запуска тяжёлого WebView.
     */
    suspend fun pollNow(
        context: Context,
        repo: DiaryRepository,
        fullYear: Boolean = false,
        notifyDiffs: Boolean = true
    ): SyncResult = withContext(Dispatchers.IO) {
        val state = repo.getState()
        val endpoints = state.endpoints
        if (endpoints.isEmpty()) return@withContext SyncResult.NO_DATA

        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val bridge = VsJsBridge(repo, ioScope, notifyDiffs = notifyDiffs) {}
        var anyOk = false
        var authFailed = false

        try {
            val today = LocalDate.now()
            val yearStart = ScheduleClock.schoolYearStart(today)
            val weeksBack = ChronoUnit.WEEKS.between(yearStart, today).toInt().coerceIn(2, 42)

            for (ep in endpoints) {
                val shifts: List<Int> = when {
                    !ep.hasDate -> listOf(0)
                    fullYear -> (-weeksBack..3).map { it * 7 }
                    else -> listOf(-7, 0, 7)
                }

                for (days in shifts) {
                    val targetUrl = if (days == 0) ep.url else shiftDates(ep.url, days)
                    val targetBody = if (days == 0) ep.body else shiftDates(ep.body, days)

                    val resp = fetchDirect(ep.method, targetUrl, targetBody, ep.headers)
                    when {
                        resp == null -> continue
                        resp.authExpired -> {
                            authFailed = true
                            break
                        }
                        resp.body.isNotBlank() -> {
                            val parsed = bridge.processExternalPayload(targetUrl, resp.body, notifyDiffs)
                            if (parsed) anyOk = true
                        }
                    }
                }
                if (authFailed) break
            }
        } finally {
            ioScope.cancel()
        }

        when {
            anyOk -> SyncResult.OK
            authFailed -> SyncResult.NEEDS_LOGIN
            else -> SyncResult.NO_DATA
        }
    }

    private data class DirectResp(val body: String, val authExpired: Boolean)

    private fun fetchDirect(
        method: String,
        urlStr: String,
        body: String,
        headers: Map<String, String>
    ): DirectResp? = runCatching {
        val cookie = CookieManager.getInstance().getCookie(urlStr)
            ?: CookieManager.getInstance().getCookie("https://vs.belregion.ru")
            ?: return null

        val url = URL(urlStr)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection &&
                (url.host.endsWith("belregion.ru") || url.host.endsWith("vsopen.ru"))
            ) {
                sslSocketFactory = permissiveSslContext.socketFactory
            }
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 12_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Cookie", cookie)
            setRequestProperty("Accept", "application/json, text/plain, */*")
            headers.forEach { (k, v) ->
                val low = k.lowercase()
                if (low != "cookie" && low != "host" && low != "content-length") {
                    setRequestProperty(k, v)
                }
            }
            if ((method == "POST" || method == "PUT") && body.isNotEmpty()) {
                doOutput = true
                if (headers.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(body) }
            }
        }

        val code = conn.responseCode
        val finalUrl = conn.url?.toString().orEmpty()
        if (code == 401 || code == 403 ||
            finalUrl.contains("esia.gosuslugi.ru") ||
            finalUrl.contains("/auth/") ||
            finalUrl.contains("/login")
        ) {
            conn.disconnect()
            return DirectResp("", authExpired = true)
        }
        if (code !in 200..299) {
            conn.disconnect()
            return null
        }

        val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
        conn.disconnect()
        if (text.startsWith("{") || text.startsWith("[")) {
            DirectResp(text, authExpired = false)
        } else {
            null
        }
    }.getOrNull()

    private fun shiftDates(input: String, days: Int): String {
        if (input.isBlank() || days == 0) return input
        val isoFmt = DateTimeFormatter.ISO_LOCAL_DATE
        val ruFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy")
        return DATE_RE.replace(input) { m ->
            val isoYear = m.groupValues[1]
            if (isoYear.isNotEmpty()) {
                val d = runCatching {
                    LocalDate.of(isoYear.toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                }.getOrNull()
                d?.plusDays(days.toLong())?.format(isoFmt) ?: m.value
            } else {
                val d = runCatching {
                    LocalDate.of(m.groupValues[6].toInt(), m.groupValues[5].toInt(), m.groupValues[4].toInt())
                }.getOrNull()
                d?.plusDays(days.toLong())?.format(ruFmt) ?: m.value
            }
        }
    }
}
