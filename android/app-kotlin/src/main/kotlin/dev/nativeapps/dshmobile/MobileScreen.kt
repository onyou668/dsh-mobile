package dev.nativeapps.dshmobile

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Process
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

private val MobileColors = lightColorScheme(
    primary = Color(0xFF075D57),
    secondaryContainer = Color(0xFFE4ECEE),
    onSecondaryContainer = Color(0xFF111C24),
    surface = Color(0xFFF3F6F6),
    onSurface = Color(0xFF111C24),
    onSurfaceVariant = Color(0xFF455D6C),
    error = Color(0xFF952E29),
)

@Composable
internal fun MobileScreen(
    state: MobileState,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    onMode: (EngineMode) -> Unit,
    onAddress: (String) -> Unit,
    onSave: () -> Unit,
    onRetryStartup: () -> Unit,
    onTargetPageFinished: (BrowserPage) -> Unit,
) {
    val browser = state.browser
    val target = state.pending
    LaunchedEffect(target, target?.status) {
        if (target != null && target.status != LoadStatus.LOADING) onTargetPageFinished(target)
    }
    val homeAlpha by animateFloatAsState(
        targetValue = if (state.settings) 0f else 1f,
        animationSpec = if (state.settings) snap() else tween(220, easing = LinearOutSlowInEasing),
        label = "homeFade",
    )
    BackHandler(enabled = state.settings) {
        if (!state.busy) onBack()
    }

    MaterialTheme(colorScheme = MobileColors) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                Header(state, browser, onOpenSettings, onBack)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    for (page in listOfNotNull(browser, state.pending)) {
                        key(page) {
                            val active = page === browser
                            Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (active) homeAlpha else 1f }) {
                                BrowserContent(page, visible = !active || !state.settings, interactive = active && !state.settings)
                                if (active && !state.settings && page.status == LoadStatus.LOADING) {
                                    Surface(Modifier.fillMaxSize()) {
                                        WaitingRing(when {
                                            page.refreshing -> "刷新中"
                                            state.mode == EngineMode.LOCAL -> "启动中"
                                            else -> "加载中"
                                        })
                                    }
                                }
                            }
                        }
                    }
                    if (browser == null && !state.settings) StartupContent(state, onRetryStartup)
                    if (state.settings) SettingsContent(state, onMode, onAddress, onSave)
                }
            }
        }
    }
}

@Composable
private fun Header(
    state: MobileState,
    browser: BrowserPage?,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
) {
    Surface(color = Color.White) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.settings) HeaderAction("‹", "返回 DSH", onBack, enabled = !state.busy)
            Text(
                if (state.settings) "引擎设置" else "DSH",
                Modifier.padding(start = 6.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            if (!state.settings) {
                if (browser != null && browser.status == LoadStatus.LOADED) {
                    HeaderAction("↻", "刷新网页", browser::reload)
                }
                Spacer(Modifier.weight(1f))
                if (!state.initializing) {
                    Text(
                        state.mode.displayName,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                HeaderAction("⚙︎", "设置", onOpenSettings, enabled = !state.busy)
            }
        }
    }
}

@Composable
private fun HeaderAction(glyph: String, label: String, action: () -> Unit, enabled: Boolean = true) {
    IconButton(
        onClick = action,
        enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label },
    ) {
        Text(glyph, fontSize = 25.sp, modifier = Modifier.clearAndSetSemantics {})
    }
}

@Composable
private fun StartupContent(state: MobileState, onRetry: () -> Unit) {
    if (state.initializing) {
        if (state.message.isNotBlank()) {
            WaitingRing(state.message.removeSuffix("…"))
            return
        }
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            ProgressRing(state.percent)
            StatusText(state.message.ifBlank { "正在初始化中" })
        }
    } else {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Text(state.mode.displayName, textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall)
            if (state.error.isNotBlank()) {
                Text(state.error, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                FilledTonalButton(onRetry, enabled = !state.busy) { Text("重试") }
            } else if (state.message.isNotBlank()) {
                StatusText(state.message)
            }
        }
    }
}

@Composable
private fun WaitingRing(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(116.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.fillMaxSize(), strokeWidth = 4.dp)
            Text(text, Modifier.padding(horizontal = 12.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SettingsContent(
    state: MobileState,
    onMode: (EngineMode) -> Unit,
    onAddress: (String) -> Unit,
    onSave: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val canSave = !state.busy && !state.initializing
    val save = {
        if (canSave) {
            focusManager.clearFocus()
            onSave()
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StatusText("默认引擎")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (mode in EngineMode.entries) {
                        val selectedMode = state.draftMode == mode
                        val modifier = Modifier.weight(1f).semantics { selected = selectedMode }
                        if (selectedMode) {
                            Button({ onMode(mode) }, modifier, enabled = !state.busy) {
                                Text(mode.displayName)
                            }
                        } else {
                            FilledTonalButton({ onMode(mode) }, modifier, enabled = !state.busy) {
                                Text(mode.displayName)
                            }
                        }
                    }
                }
                if (state.draftMode == EngineMode.LOCAL) {
                    Text("本地引擎地址（只读）")
                    Surface(color = Color.White, shape = MaterialTheme.shapes.small) {
                        Box(Modifier.fillMaxWidth().padding(12.dp)) {
                            StatusText(state.localAddress.ifBlank { "启动后分配回环地址" })
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = state.draftAddress,
                        onValueChange = onAddress,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !state.busy,
                        label = { Text("远程引擎地址") },
                        placeholder = { Text("https://dsh.example.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { save() }),
                    )
                }
                if (state.busy || state.initializing) {
                    if (state.initializing && state.message.isBlank()) {
                        ProgressRing(state.percent)
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            if (state.message.isNotBlank()) StatusText(state.message)
                        }
                    }
                }
                if (state.error.isNotBlank()) Text(state.error, color = MaterialTheme.colorScheme.error)
                Button(save, Modifier.fillMaxWidth(), enabled = canSave) { Text("保存设置") }
            }
        }
    }
}

@Composable
private fun StatusText(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ProgressRing(percent: Int) {
    val progress = percent.coerceIn(0, 100)
    Box(Modifier.size(92.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { progress / 100f },
            modifier = Modifier.fillMaxSize(),
            strokeWidth = 5.dp,
            trackColor = Color(0xFFDCE8E7),
        )
        Text("$progress%", fontSize = 21.sp, fontWeight = FontWeight.Bold)
    }
}

private val EngineMode.displayName: String
    get() = if (this == EngineMode.LOCAL) "本地引擎" else "远程引擎"

internal enum class LoadStatus { LOADING, LOADED, FAILED }

internal class BrowserPage(
    val launchUrl: String,
    private val localEngine: Boolean = false,
    verifyEnginePage: Boolean = false,
) {
    private var checkingEnginePage = verifyEnginePage
    var error by mutableStateOf("")
        private set
    var refreshing by mutableStateOf(false)
        private set
    var status by mutableStateOf(LoadStatus.LOADING)
        private set
    var rendererGone by mutableStateOf(false)
        private set
    var generation by mutableIntStateOf(0)
        private set
    private var activeUrl = launchUrl
    private var navigationId = 0L
    private var webView: WebView? = null
    private var fileSelection: ValueCallback<Array<Uri>>? = null
    private val handler = Handler(Looper.getMainLooper())
    private val loadTimeout = Runnable { webView?.let { fail(it, activeUrl, "网页加载超时，请检查引擎地址后重试。") } }

    @SuppressLint("SetJavaScriptEnabled")
    fun attach(view: WebView, launchFilePicker: (Intent) -> Unit) {
        webView = view
        activeUrl = launchUrl
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams,
            ): Boolean {
                if (view !== webView || fileSelection != null) return false
                fileSelection = callback
                try {
                    launchFilePicker(params.createIntent())
                } catch (_: ActivityNotFoundException) {
                    finishFileSelection(null)
                }
                return true
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.isForMainFrame && checkingEnginePage && !sameOrigin(request.url, Uri.parse(launchUrl))) {
                    fail(view, activeUrl, "目标网页跳转到了其他站点。请检查引擎登录链接。")
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (view !== webView || (checkingEnginePage && status == LoadStatus.FAILED)) return
                activeUrl = url
                navigationId++
                status = LoadStatus.LOADING
                if (!checkingEnginePage) scheduleTimeout()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (view !== webView || url != activeUrl || status != LoadStatus.LOADING) return
                waitForContent(view, navigationId)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail(view, request.url.toString())
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (!request.isForMainFrame) return
                val message = when (response.statusCode) {
                    401, 403 -> "引擎需要登录或权限不足。请在引擎设置中填写有效的登录链接。"
                    else -> "引擎网页返回错误（HTTP ${response.statusCode}）。"
                }
                fail(view, request.url.toString(), message)
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (error.url == activeUrl) fail(view, activeUrl, "HTTPS 证书验证失败，请检查远程地址。")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === webView) {
                    handler.removeCallbacks(loadTimeout)
                    webView = null
                    finishFileSelection(null)
                    rendererGone = true
                    error = "网页渲染进程已退出，请重试加载。"
                    status = LoadStatus.FAILED
                }
                return true
            }
        }
        scheduleTimeout()
        view.loadUrl(launchUrl)
    }

    private fun scheduleTimeout() {
        handler.removeCallbacks(loadTimeout)
        handler.postDelayed(loadTimeout, 30_000)
    }

    private fun isLoading(view: WebView, requestId: Long): Boolean =
        view === webView && requestId == navigationId && status == LoadStatus.LOADING

    private fun waitForContent(view: WebView, requestId: Long) {
        if (!isLoading(view, requestId)) return
        // An empty HTML shell can finish loading and become drawable before the web app mounts.
        val documentUrl = Uri.parse(activeUrl)
        val launch = Uri.parse(launchUrl)
        val sameOrigin = sameOrigin(documentUrl, launch)
        val viewportFix = localEngine && sameOrigin
        if (checkingEnginePage && !sameOrigin) {
            fail(view, activeUrl, "目标网页跳转到了其他站点。请检查引擎登录链接。")
            return
        }
        val contentProbe = if (viewportFix) LOCAL_CONTENT_PROBE else CONTENT_PROBE
        val probe = if (checkingEnginePage) "if ($ENGINE_PAGE_PROBE) { $contentProbe } else { false }" else contentProbe
        view.evaluateJavascript(probe) { result ->
            if (!isLoading(view, requestId)) return@evaluateJavascript
            if (result != "true") {
                handler.postDelayed({ waitForContent(view, requestId) }, 150)
                return@evaluateJavascript
            }
            view.postVisualStateCallback(requestId, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (!isLoading(view, requestId)) return
                    handler.removeCallbacks(loadTimeout)
                    refreshing = false
                    checkingEnginePage = false
                    status = LoadStatus.LOADED
                }
            })
        }
    }

    private fun fail(view: WebView, url: String, message: String = "无法加载引擎网页，请检查连接后重试。") {
        if (view !== webView || url != activeUrl || status != LoadStatus.LOADING) return
        handler.removeCallbacks(loadTimeout)
        activeUrl = url
        error = message
        status = LoadStatus.FAILED
    }

    fun reload() {
        val retryUrl = activeUrl.takeIf { status == LoadStatus.FAILED }
        refreshing = true
        navigationId++
        status = LoadStatus.LOADING
        scheduleTimeout()
        if (rendererGone) {
            generation++
            rendererGone = false
        } else if (retryUrl != null) {
            webView?.loadUrl(retryUrl)
        } else {
            webView?.reload()
        }
    }

    fun release(view: WebView) {
        if (view === webView) {
            handler.removeCallbacks(loadTimeout)
            webView = null
            finishFileSelection(null)
            view.stopLoading()
        }
        view.destroy()
    }

    fun finishFileSelection(uris: Array<Uri>?) {
        val callback = fileSelection
        fileSelection = null
        callback?.onReceiveValue(uris)
    }

    private fun sameOrigin(first: Uri, second: Uri): Boolean {
        fun port(uri: Uri) = if (uri.port != -1) uri.port else if (uri.scheme.equals("https", true)) 443 else 80
        return first.scheme.equals(second.scheme, true) && first.host.equals(second.host, true) && port(first) == port(second)
    }

    private companion object {
        private val VIEWPORT_FIX = """
            (() => {
              if (document.title !== "DeepSeek Harness" || !document.body ||
                  innerHeight <= 0 || document.documentElement.style.getPropertyValue("--dsh-webview-vh")) return;
              const probe = document.createElement("div");
              probe.style.cssText = "position:fixed;height:100vh;visibility:hidden;pointer-events:none";
              document.body.append(probe);
              const broken = probe.getBoundingClientRect().height === 0;
              probe.remove();
              if (!broken) return;
              const units = /(-?(?:[0-9]*[.])?[0-9]+)(?:dvh|lvh|svh|vh)\b/gi;
              const root = document.getElementById("root");
              const resize = () => {
                if (innerHeight <= 0) return;
                document.documentElement.style.setProperty("--dsh-webview-vh", (innerHeight / 100) + "px");
                document.documentElement.style.setProperty("height", innerHeight + "px", "important");
                document.body.style.setProperty("height", "100%", "important");
                // Settings mounts an absolute overlay in a portal under body.
                document.body.style.position = "relative";
                if (root) root.style.setProperty("height", "100%", "important");
              };
              resize();
              window.addEventListener("resize", resize);
              const patch = rules => {
                for (const rule of rules) {
                  if (rule.style) {
                    for (const name of Array.from(rule.style)) {
                      const value = rule.style.getPropertyValue(name);
                      const fixed = value.replace(units, (_, number) => "calc(" + number + " * var(--dsh-webview-vh))");
                      if (fixed !== value) {
                        rule.style.setProperty(name, fixed, rule.style.getPropertyPriority(name));
                      }
                    }
                  }
                  if (rule.cssRules) patch(rule.cssRules);
                }
              };
              const patchSheet = sheet => {
                if (!sheet) return;
                try { patch(sheet.cssRules); } catch (error) { if (error.name !== "SecurityError") throw error; }
              };
              for (const sheet of document.styleSheets) patchSheet(sheet);
              document.addEventListener("load", event => {
                if (event.target instanceof HTMLLinkElement) patchSheet(event.target.sheet);
              }, true);
              new MutationObserver(records => {
                for (const record of records) {
                  for (const node of record.addedNodes) {
                    if (node instanceof HTMLStyleElement) patchSheet(node.sheet);
                  }
                }
              }).observe(document.head, { childList: true });
            })();
        """.trimIndent()

        private val CONTENT_PROBE = """
            (() => {
                const body = document.body;
                if (!body || body.getClientRects().length === 0) return false;
                if (body.innerText.trim()) return true;
                return Array.from(body.querySelectorAll("button, input, textarea, [contenteditable], img, canvas")).some(node => {
                    const bounds = node.getBoundingClientRect();
                    return bounds.width > 0 && bounds.height > 0 && getComputedStyle(node).visibility === "visible";
                });
            })()
        """.trimIndent()
        val LOCAL_CONTENT_PROBE = VIEWPORT_FIX + Char(10) + CONTENT_PROBE
        const val ENGINE_PAGE_PROBE =
            "document.title === 'DeepSeek Harness' && !!document.querySelector('#root > *')"
    }
}

@Composable
private fun BrowserContent(page: BrowserPage, visible: Boolean, interactive: Boolean) {
    Column(Modifier.fillMaxSize()) {
        if (interactive && page.status == LoadStatus.FAILED) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(page.error, color = MaterialTheme.colorScheme.error)
                FilledTonalButton(page::reload, Modifier.fillMaxWidth()) { Text("重试加载") }
            }
        }
        if (!page.rendererGone) {
            key(page, page.generation) {
                val context = LocalContext.current
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                    val uris = if (result.resultCode == Activity.RESULT_OK) {
                        val data = result.data
                        val clipData = data?.clipData
                        val picked = if (clipData != null) {
                            List(clipData.itemCount) { clipData.getItemAt(it).uri }
                        } else {
                            listOfNotNull(data?.data)
                        }
                        picked.filterNotNull()
                            .filter { uri ->
                                uri.scheme == ContentResolver.SCHEME_CONTENT &&
                                    context.checkUriPermission(
                                        uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                    ) == PackageManager.PERMISSION_GRANTED
                            }
                            .takeIf { it.isNotEmpty() }
                            ?.toTypedArray()
                    } else {
                        null
                    }
                    page.finishFileSelection(uris)
                }
                AndroidView(
                    factory = { viewContext ->
                        WebView(viewContext).also { view -> page.attach(view) { intent -> picker.launch(intent) } }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    onRelease = page::release,
                    update = { view ->
                        view.importantForAccessibility = if (interactive) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                            else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        val visibility = if (visible) View.VISIBLE else View.INVISIBLE
                        if (view.visibility != visibility) {
                            if (!visible) view.clearFocus()
                            view.visibility = visibility
                        }
                    },
                )
            }
        }
    }
}
