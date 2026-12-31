package dev.nativeapps.dshmobile

import android.app.Activity
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class EngineSmoke : Instrumentation() {
    private var notificationOnly = false
    private var browserOnly = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        notificationOnly = arguments?.getString("notificationOnly") == "true"
        browserOnly = arguments?.getString("browserOnly") == "true"
        start()
    }

    override fun onStart() {
        if (browserOnly) {
            verifyBrowserReadiness()
            return
        }
        if (notificationOnly) {
            verifyStartupNotification()
            return
        }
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

    private fun verifyStartupNotification() {
        val result = Bundle()
        val manager = targetContext.getSystemService(NotificationManager::class.java)
        val notification = StartupNotification(targetContext, MainActivity::class.java)
        fun posted(stage: String, percent: Int, text: String): Bundle {
            notification.update(stage, percent)
            val deadline = SystemClock.elapsedRealtime() + 3_000
            do {
                val extras = manager.activeNotifications.firstOrNull { it.id == 10 }?.notification?.extras
                if (extras?.getCharSequence(Notification.EXTRA_TEXT)?.startsWith(text) == true) return extras
                SystemClock.sleep(25)
            } while (SystemClock.elapsedRealtime() < deadline)
            error("Notification did not show $text")
        }
        var outcome = Activity.RESULT_CANCELED
        try {
            val downloading = posted("downloading", 69, "正在下载文件系统")
            check(downloading.getInt(Notification.EXTRA_PROGRESS) == 100) { "Download must show 100%" }
            val extracting = posted("extracting", 85, "正在解压文件系统")
            check(extracting.getInt(Notification.EXTRA_PROGRESS_MAX) == 0) { "Extraction retained a progress bar" }
            val starting = posted("starting", 95, "本地引擎正在启动")
            check(starting.getInt(Notification.EXTRA_PROGRESS_MAX) == 0 &&
                starting.getCharSequence(Notification.EXTRA_TEXT) == "本地引擎正在启动") {
                "Startup retained a progress bar or showed the wrong status"
            }
            val ready = posted("ready", 100, "本地引擎已就绪")
            check(ready.getInt(Notification.EXTRA_PROGRESS_MAX) == 0) { "Ready retained a progress bar" }
            outcome = Activity.RESULT_OK
            result.putString("stream", "Download and startup notification transitions passed")
        } catch (failure: Exception) {
            result.putString("stream", "Notification test failed: ${failure.message}")
        } finally {
            manager.cancel(10)
            finish(outcome, result)
        }
    }

    private fun verifyBrowserReadiness() {
        val activity = startActivitySync(Intent(targetContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        val page = BrowserPage("data:text/html;charset=utf-8," + Uri.encode("<body><div id=app></div></body>"))
        lateinit var view: WebView
        val result = Bundle()
        var outcome = Activity.RESULT_CANCELED
        fun awaitCheck(check: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 8_000
            do {
                var matched = false
                runOnMainSync { matched = check() }
                if (matched) return
                SystemClock.sleep(25)
            } while (SystemClock.elapsedRealtime() < deadline)
            error("Timed out waiting for WebView")
        }
        try {
            runOnMainSync {
                view = WebView(activity)
                activity.addContentView(view, ViewGroup.LayoutParams(-1, -1))
                page.attach(view) {}
            }
            awaitCheck { view.progress == 100 && view.url?.startsWith("data:") == true }
            val painted = CountDownLatch(1)
            runOnMainSync {
                view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) { painted.countDown() }
                })
            }
            check(painted.await(8, TimeUnit.SECONDS)) { "Empty frame did not become drawable" }
            runOnMainSync {
                check(page.status == LoadStatus.LOADING) { "Blank WebView was exposed before content mounted" }
                view.evaluateJavascript("document.querySelector('#app').innerHTML = '<button>Open chat</button>'", null)
            }
            awaitCheck { page.status == LoadStatus.LOADED }
            result.putString("stream", "WebView waits for visible content before display")
            outcome = Activity.RESULT_OK
        } catch (failure: Exception) {
            result.putString("stream", "Browser readiness failed: ${failure.message}")
        } finally {
            runOnMainSync {
                (view.parent as? ViewGroup)?.removeView(view)
                page.release(view)
                activity.finish()
            }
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
        fun load(url: URL, expected: LoadStatus) {
            val page = BrowserPage(url.toString(), localEngine = true, verifyEnginePage = true)
            lateinit var view: WebView
            try {
                runOnMainSync {
                    view = WebView(activity)
                    activity.addContentView(view, ViewGroup.LayoutParams(-1, -1))
                    page.attach(view) {}
                }
                val deadline = SystemClock.elapsedRealtime() + 35_000
                var status = LoadStatus.LOADING
                var error = ""
                do {
                    runOnMainSync {
                        status = page.status
                        error = page.error
                    }
                    if (status != LoadStatus.LOADING) break
                    SystemClock.sleep(50)
                } while (SystemClock.elapsedRealtime() < deadline)
                check(status == expected) { "Expected $expected, got $status: $error" }
                if (expected == LoadStatus.FAILED) {
                    check(error.contains("需要登录")) { "Unauthenticated page did not report an authentication error" }
                }
            } finally {
                runOnMainSync {
                    (view.parent as? ViewGroup)?.removeView(view)
                    page.release(view)
                }
            }
        }
        try {
            load(root, LoadStatus.FAILED)
            load(login, LoadStatus.LOADED)
        } finally {
            runOnMainSync { activity.finish() }
        }
    }

    private fun expect(connection: HttpURLConnection, expected: Int) {
        val actual = connection.responseCode
        if (actual != expected) throw AssertionError("Expected HTTP $expected, got $actual")
    }
}
