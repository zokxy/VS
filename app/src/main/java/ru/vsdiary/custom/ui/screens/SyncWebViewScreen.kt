package ru.vsdiary.custom.ui.screens

import android.annotation.SuppressLint
import android.net.Uri
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import ru.vsdiary.custom.data.DiaryRepository
import ru.vsdiary.custom.data.SyncLogEntry
import ru.vsdiary.custom.sync.VsJsBridge

private const val VS_URL = "https://vs.belregion.ru/services"
private const val CHROME_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SyncWebViewScreen(
    repo: DiaryRepository,
    logs: List<SyncLogEntry>,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var progress by remember { mutableFloatStateOf(0f) }
    var statusText by remember { mutableStateOf("Войди через Госуслуги 1 раз — куки сохранятся") }
    var showLogs by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Color.White)
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                Text(
                    text = "Виртуальная школа · v1.0.2",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Text(
                    text = statusText,
                    color = Color(0xFF9E9EA6),
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
            IconButton(onClick = { showLogs = !showLogs }) {
                Icon(
                    Icons.Rounded.Code,
                    contentDescription = "Logs",
                    tint = if (showLogs) MaterialTheme.colorScheme.secondary else Color.White
                )
            }
            IconButton(onClick = { webViewRef?.reload() }) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Reload", tint = Color.White)
            }
        }

        if (progress in 0.01f..0.99f) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = MaterialTheme.colorScheme.secondary
            )
        }

        if (showLogs) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0A0A0D))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Text(
                        text = "Перехваченные JSON-ответы (${logs.size})",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
                items(logs) { entry ->
                    Surface(
                        color = Color(0xFF16161B),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "${entry.timestamp} · ${entry.url}",
                                color = MaterialTheme.colorScheme.secondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = entry.preview,
                                color = Color(0xFFD0D0D6),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 6
                            )
                        }
                    }
                }
            }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)

                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        settings.setSupportMultipleWindows(false)
                        settings.userAgentString = CHROME_UA

                        addJavascriptInterface(
                            VsJsBridge(repo, scope) { msg -> statusText = msg },
                            "VsBridge"
                        )
                        VsJsBridge.installDocumentStartHook(this)

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress / 100f
                            }
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val uri = request?.url ?: return false
                                val url = uri.toString()
                                val host = uri.host.orEmpty()
                                // Сайт школы редиректит на http://... — поднимаем до https://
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
                                ) {
                                    handler?.proceed()
                                } else {
                                    handler?.cancel()
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true) {
                                    val failed = request.url.toString()
                                    val host = request.url.host.orEmpty()
                                    if (failed.startsWith("http://") &&
                                        (host.endsWith("belregion.ru") || host.endsWith("vsopen.ru"))
                                    ) {
                                        // ERR_CLEARTEXT_NOT_PERMITTED и подобные: пробуем https
                                        view?.loadUrl("https://" + failed.removePrefix("http://"))
                                        return
                                    }
                                    statusText = "${error?.description} · ${request.url}"
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                CookieManager.getInstance().flush()
                                view?.evaluateJavascript(VsJsBridge.INJECT_HOOK_JS, null)
                                if (url != null &&
                                    url.contains("vs.belregion.ru") &&
                                    !url.contains("/auth/") &&
                                    !url.contains("login")
                                ) {
                                    statusText = "Авторизовано · куки сохранены"
                                }
                            }
                        }

                        loadUrl(VS_URL)
                        webViewRef = this
                    }
                }
            )
        }
    }
}