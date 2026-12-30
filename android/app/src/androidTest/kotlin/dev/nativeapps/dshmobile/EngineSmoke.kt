package dev.nativeapps.dshmobile

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class EngineSmoke : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val engine = LocalEngine(targetContext)
        var outcome = Activity.RESULT_CANCELED
        var step = "startup"
        try {
            val stages = mutableListOf<Pair<String, Int>>()
            val login = URL(engine.start { stage, percent -> stages.add(stage to percent) })
            if (stages.firstOrNull() != ("checking" to 0) || stages.lastOrNull() != ("ready" to 100) ||
                ("starting" to 95) !in stages || stages.dropLast(1).any { it.second >= 100 } ||
                stages.zipWithNext().any { (before, after) -> before.second > after.second }
            ) throw AssertionError("Unexpected initialization progress: $stages")
            val root = URL(login.protocol, login.host, login.port, "/")
            step = "anonymous request"
            val anonymous = connect(root)
            expect(anonymous, 401)
            anonymous.disconnect()
            step = "login exchange"
            val exchange = connect(login)
            expect(exchange, 303)
            val cookie = exchange.getHeaderField("Set-Cookie")
            exchange.disconnect()
            if (cookie == null) throw AssertionError("Session cookie missing")
            step = "authenticated request"
            val authenticated = connect(root)
            authenticated.setRequestProperty("Cookie", cookie.substringBefore(';'))
            expect(authenticated, 200)
            authenticated.disconnect()
            step = "WebView login"
            verifyWebView(login, root)
            result.putString("stream", "Engine startup, HTTP authentication, and WebView login passed")
            outcome = Activity.RESULT_OK
        } catch (failure: Throwable) {
            if (failure !is Exception && failure !is AssertionError) throw failure
            val detail = failure.message?.takeUnless { it.contains("://") } ?: failure.javaClass.simpleName
            result.putString("stream", "Engine smoke failed at $step: $detail")
        } finally {
            engine.stop()
            finish(outcome, result)
        }
    }

    private fun connect(url: URL): HttpURLConnection {
        val connection = url.openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        return connection
    }

    private fun verifyWebView(login: URL, root: URL) {
        val intent = Intent(targetContext, MainActivity::class.java)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = startActivitySync(intent)
        val loaded = CountDownLatch(1)
        val pageReady = AtomicBoolean()
        var view: WebView? = null
        try {
            runOnMainSync {
                val webView = WebView(activity)
                view = webView
                webView.settings.javaScriptEnabled = true
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(web: WebView, url: String) {
                        if (url != root.toString()) return
                        web.evaluateJavascript(
                            "Boolean(document.title && document.querySelector('script[type=module]'))",
                        ) { value ->
                            pageReady.set(value == "true")
                            loaded.countDown()
                        }
                    }
                }
                activity.addContentView(webView, ViewGroup.LayoutParams(-1, -1))
                webView.loadUrl(login.toString())
            }
            if (!loaded.await(30, TimeUnit.SECONDS) || !pageReady.get()) {
                throw AssertionError("Authenticated Harness HTML did not load in WebView")
            }
        } finally {
            runOnMainSync {
                view?.destroy()
                activity.finish()
            }
        }
    }

    private fun expect(connection: HttpURLConnection, expected: Int) {
        val actual = connection.responseCode
        if (actual != expected) throw AssertionError("Expected HTTP $expected, got $actual")
    }
}
