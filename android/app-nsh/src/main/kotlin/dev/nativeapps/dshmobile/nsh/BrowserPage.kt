package dev.nativeapps.dshmobile.nsh

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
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
import android.widget.FrameLayout

internal enum class LoadStatus { LOADING, LOADED, FAILED }

internal class BrowserPage(
    val launchUrl: String,
    private val localEngine: Boolean = false,
    verifyEnginePage: Boolean = false,
    var onChanged: (BrowserPage) -> Unit,
    var launchFilePicker: (BrowserPage, Intent) -> Boolean,
) {
    private var checkingEnginePage = verifyEnginePage
    var error = ""
        private set
    var status = LoadStatus.LOADING
        private set(value) {
            if (field == value) return
            field = value
            onChanged(this)
        }
    private var visible = false
    private var frame: FrameLayout? = null
    private var activeUrl = launchUrl
    private var navigationId = 0L
    private var webView: WebView? = null
    private var fileSelection: ValueCallback<Array<Uri>>? = null
    private val handler = Handler(Looper.getMainLooper())
    private val loadTimeout = Runnable { webView?.let { fail(it, activeUrl, "网页加载超时，请检查引擎地址后重试。") } }

    fun attach(container: FrameLayout) {
        if (webView?.parent === container) return
        frame = container
        val view = WebView(container.context)
        container.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        attachWebView(view)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun attachWebView(view: WebView) {
        webView = view
        activeUrl = launchUrl
        setInteractive(visible)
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
                if (view !== webView || !visible || fileSelection != null) return false
                val launched = launchFilePicker(this@BrowserPage, params.createIntent())
                if (launched) fileSelection = callback
                return launched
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
                    frame?.removeView(view)
                    view.destroy()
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
        navigationId++
        status = LoadStatus.LOADING
        val view = webView
        if (view == null) {
            frame?.let(::attach)
            return
        }
        scheduleTimeout()
        if (retryUrl == null) view.reload() else view.loadUrl(retryUrl)
    }

    fun setInteractive(interactive: Boolean) {
        visible = interactive
        webView?.apply {
            // A staged page must remain attached and laid out for postVisualStateCallback.
            alpha = if (interactive) 1f else 0f
            importantForAccessibility = if (interactive) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (!interactive) clearFocus()
        }
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        val view = webView
        webView = null
        finishFileSelection(null)
        if (view != null) {
            frame?.removeView(view)
            view.stopLoading()
            view.destroy()
        }
        frame = null
    }

    private fun sameOrigin(first: Uri, second: Uri): Boolean {
        fun port(uri: Uri) = if (uri.port != -1) uri.port else if (uri.scheme.equals("https", true)) 443 else 80
        return first.scheme.equals(second.scheme, true) && first.host.equals(second.host, true) && port(first) == port(second)
    }

    fun finishFileSelection(uris: Array<Uri>?) {
        val callback = fileSelection
        fileSelection = null
        callback?.onReceiveValue(uris)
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
