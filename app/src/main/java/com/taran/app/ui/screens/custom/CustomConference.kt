package com.taran.app.ui.screens.custom

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.taran.app.R
import com.taran.app.data.AppPreferences
import com.taran.app.data.config.ClientConfig
import com.taran.app.data.config.toCoreJson
import com.taran.app.data.server.ServerOpts
import com.taran.app.domain.proxy.ProxyEngine
import com.taran.core.mobile.Mobile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.net.URI

internal fun conferenceOrigin(url: String): String? = runCatching {
    val uri = URI(url)
    require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && url.length <= 8192)
    require(uri.port == -1 || uri.port in 1..65535)
    val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
    "https://${uri.host.lowercase(java.util.Locale.ROOT)}$port"
}.getOrNull()

data class CustomConferenceState(
    val visible: Boolean = false,
    @param:StringRes val message: Int = R.string.custom_waiting,
    val verified: Boolean = false,
    val hasPage: Boolean = false
)

/** Application-context WebView survives hiding the window, but is destroyed on disconnect. */
@SuppressLint("StaticFieldLeak") // Process-owned WebView uses applicationContext; close() destroys it.
object CustomConference : KoinComponent {
    private val prefs: AppPreferences by inject()
    private val engine: ProxyEngine by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(CustomConferenceState())
    val state = mutableState.asStateFlow()
    private var page: WebView? = null
    @Volatile private var generation = 0L
    private val nativeLock = Any()
    private var probing = false
    @Volatile private var probeGeneration = 0L
    private val probeLock = Mutex()
    private var configJson = ""
    private var onReady: (() -> Unit)? = null

    fun open(context: Context, config: ClientConfig, opts: ServerOpts, ready: () -> Unit = {}) {
        scope.launch {
            if (engine.isRunning) return@launch
            disposePage()
            val gen = ++generation
            mutableState.value = CustomConferenceState(visible = true)
            try {
                val origin = conferenceOrigin(config.connectionLink)
                if (origin == null) { fail(R.string.custom_invalid_url); return@launch }
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) ||
                    !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    fail(R.string.custom_update_webview); return@launch
                }
                onReady = ready
                val snapshot = config.toCoreJson(opts, ownClientId = prefs.ownClientId())
                if (generation != gen) return@launch
                configJson = snapshot
                page = createPage(context.applicationContext, origin, config.connectionLink, gen)
                mutableState.value = mutableState.value.copy(hasPage = true)
            } catch (_: Exception) {
                if (generation == gen) {
                    disposePage()
                    fail(R.string.custom_browser_failed)
                }
            }
        }
    }

    private fun receive(source: String, json: String, gen: Long) {
        if (generation != gen || json.length > 65536) return
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                synchronized(nativeLock) { generation == gen && runCatching { Mobile.setCustomTURN(source, json) }.isSuccess }
            }
            if (generation != gen || !imported || probing || mutableState.value.verified) return@launch
            probing = true
            val attempt = ++probeGeneration
            mutableState.value = mutableState.value.copy(message = R.string.custom_checking)
            val probeConfig = configJson
            val verified = withContext(Dispatchers.IO) {
                probeLock.withLock {
                    generation == gen && probeGeneration == attempt && runCatching { Mobile.probeCustomTURN(probeConfig) }.isSuccess
                }
            }
            if (generation != gen || probeGeneration != attempt) return@launch
            probing = false
            if (verified) {
                mutableState.value = CustomConferenceState(visible = false, message = R.string.custom_verified, verified = true)
                val callback = onReady; onReady = null; callback?.invoke()
            } else {
                mutableState.value = mutableState.value.copy(message = R.string.custom_probe_failed)
            }
        }
    }

    fun retry() {
        scope.launch {
            ++probeGeneration
            Mobile.cancelCustomTURNProbe()
            probing = false
            mutableState.value = mutableState.value.copy(message = R.string.custom_waiting, hasPage = page != null)
            page?.reload()
        }
    }

    fun close() {
        scope.launch {
            ++generation
            disposePage()
            mutableState.value = CustomConferenceState()
        }
    }

    private fun fail(@StringRes message: Int) {
        mutableState.value = CustomConferenceState(visible = true, message = message)
    }

    private fun disposePage() {
        ++probeGeneration
        synchronized(nativeLock) { Mobile.clearCustomTURN() }
        probing = false; onReady = null; configJson = ""
        page?.apply {
            (parent as? ViewGroup)?.removeView(this)
            stopLoading(); loadUrl("about:blank"); destroy()
        }
        page = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createPage(context: Context, origin: String, source: String, gen: Long): WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        settings.setSupportMultipleWindows(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, false)
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) { request.deny() }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                conferenceOrigin(request.url.toString()) == null
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {
                handler.cancel()
                if (generation == gen) fail(R.string.custom_tls_error)
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (generation == gen) { ++generation; disposePage(); fail(R.string.custom_renderer_failed) }
                return true
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(this, "taranTurn", setOf(origin)) { _, message, sourceOrigin, mainFrame, _ ->
                if (mainFrame && sourceOrigin.toString().trimEnd('/') == origin.trimEnd('/')) {
                    runCatching { message.data }.getOrNull()?.let { receive(source, it, gen) }
                }
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(this, context.assets.open("custom-turn-capture.js").bufferedReader().use { it.readText() }, setOf(origin))
        }
        loadUrl(source)
    }

    internal fun view(): WebView? = page
}

@Composable
fun CustomConferenceHost() {
    val state by CustomConference.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    DisposableEffect(context) {
        onDispose {
            if ((context as? android.app.Activity)?.isFinishing == true && CustomConference.state.value.visible) {
                CustomConference.close()
            }
        }
    }
    if (!state.visible) return
    Dialog(onDismissRequest = CustomConference::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.material3.Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Text(stringResource(R.string.provider_custom), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))
                Text(stringResource(state.message), modifier = Modifier.padding(horizontal = 12.dp))
                Text(stringResource(R.string.custom_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                androidx.compose.foundation.layout.Row {
                    TextButton(onClick = CustomConference::retry) { Text(stringResource(R.string.custom_reload)) }
                    TextButton(onClick = CustomConference::close) { Text(stringResource(R.string.cancel)) }
                }
                val page = CustomConference.view()
                if (page != null) AndroidView(
                    factory = { (page.parent as? ViewGroup)?.removeView(page); page },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    onRelease = { (it.parent as? ViewGroup)?.removeView(it) }
                )
            }
        }
    }
}
