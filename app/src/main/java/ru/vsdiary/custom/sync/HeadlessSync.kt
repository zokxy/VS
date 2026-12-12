package ru.vsdiary.custom.sync

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.net.http.SslError
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.vsdiary.custom.data.DiaryRepository
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class SyncResult { OK, NEEDS_LOGIN, NO_DATA }

/**
 * Фоновая синхронизация без экрана: невидимый WebView открывает Виртуальную школу
 * с уже сохранёнными куками, перехватчик забирает JSON и обновляет данные и виджет.
 */
object HeadlessSync {
    private const val VS_URL = "https://vs.belregion.ru/services"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private const val TIMEOUT_MS = 45_000L
    private const val STEP_MS = 500L
    private const val QUIET_MS = 5_000L
    private const val SWEEP_EVERY_MS = 6 * 60 * 60 * 1000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun run(context: Context, repo: DiaryRepository): SyncResult =
        withContext(Dispatchers.Main) {
            val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val gotData = AtomicBoolean(false)
            val lastData = AtomicLong(0L)
            val prefs = context.applicationContext.getSharedPreferences("vs_sync", Context.MODE_PRIVATE)
            val allowSweep = System.currentTimeMillis() - prefs.getLong("last_sweep", 0L) > SWEEP_EVERY_MS
            val webView = WebView(context.applicationContext)
            val sweepCb: (String, Int, Int, Int) -> Unit = { u, st, from, to ->
                prefs.edit().putLong("last_sweep", System.currentTimeMillis()).apply()
                VsJsBridge.runSweep(webView, u, st, from, to)
            }
            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(webView, true)

                webView.settings.javaScriptEnabled = true
                webView.settings.domStorageEnabled = true
                webView.settings.userAgentString = UA

                webView.addJavascriptInterface(
                    VsJsBridge(
                        repo,
                        ioScope,
                        onScheduleUrl = if (allowSweep) sweepCb else null,
                        onStatus = {
                            gotData.set(true)
                            lastData.set(SystemClock.elapsedRealtime())
                        }
                    ),
                    "VsBridge"
                )
                VsJsBridge.installDocumentStartHook(webView)

                webView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val uri = request?.url ?: return false
                        val url = uri.toString()
                        val host = uri.host.orEmpty()
                        if (url.startsWith("http://") &&
                            (host.endsWith("belregion.ru") || host.endsWith("vsopen.ru"))
                        ) {
                            view?.loadUrl("https://" + url.removePrefix("http://"))
                            return true
                        }
                        return !(url.startsWith("http://") || url.startsWith("https://"))
                    }

                    @SuppressLint("WebViewClientOnReceivedSslError")
                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?
                    ) {
                        val host = error?.url?.let { Uri.parse(it).host } ?: ""
                        if (host.endsWith("belregion.ru") ||
                            host.endsWith("vsopen.ru") ||
                            host.endsWith("gosuslugi.ru")
                        ) handler?.proceed() else handler?.cancel()
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        CookieManager.getInstance().flush()
                        view?.evaluateJavascript(VsJsBridge.INJECT_HOOK_JS, null)
                    }
                }

                webView.loadUrl(VS_URL)

                var waited = 0L
                while (waited < TIMEOUT_MS) {
                    delay(STEP_MS)
                    waited += STEP_MS
                    if (gotData.get() && SystemClock.elapsedRealtime() - lastData.get() >= QUIET_MS) break
                }

                val finalUrl = webView.url.orEmpty()
                val onLoginPage = finalUrl.contains("esia.gosuslugi.ru") ||
                    finalUrl.contains("/auth/") ||
                    finalUrl.contains("login")

                cm.flush()
                when {
                    gotData.get() -> SyncResult.OK
                    onLoginPage -> SyncResult.NEEDS_LOGIN
                    else -> SyncResult.NO_DATA
                }
            } finally {
                webView.stopLoading()
                webView.destroy()
                ioScope.cancel()
            }
        }
}
