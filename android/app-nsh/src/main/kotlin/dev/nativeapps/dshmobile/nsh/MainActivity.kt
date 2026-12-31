package dev.nativeapps.dshmobile.nsh

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.view.MotionEvent
import android.webkit.CookieManager
import android.widget.FrameLayout
import android.widget.TextView
import com.longbridge.nsh.NshComponent
import com.longbridge.nsh.NshHostReply
import com.longbridge.nsh.NshView
import dev.nativeapps.dshmobile.LocalEngine
import dev.nativeapps.dshmobile.StartupNotification
import dev.nativeapps.dshmobile.saveEngineSelection
import java.net.URI
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private enum class Mode { LOCAL, REMOTE }

    private lateinit var nsh: NshView
    private lateinit var engine: LocalEngine
    private lateinit var notification: StartupNotification
    private val worker = Executors.newSingleThreadExecutor()
    private val preferences by lazy { getSharedPreferences("engine-settings", MODE_PRIVATE) }
    private var mode = Mode.LOCAL
    private var remoteAddress = ""
    private var localAddress = ""
    private var busy = false
    private var initializing = false
    private var percent = 0
    private var message = ""
    private var error = ""
    private var localRunning = false // Accessed on the engine worker.
    private var active: BrowserPage? = null
    private var pending: BrowserPage? = null
    private var committing = false
    private var browserHost: BrowserHost? = null
    private var pickerPage: BrowserPage? = null
    private var closed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = LocalEngine(applicationContext)
        notification = StartupNotification(this, MainActivity::class.java)
        mode = if (preferences.getString("mode", null) == Mode.REMOTE.name) Mode.REMOTE else Mode.LOCAL
        remoteAddress = preferences.getString("remote", "").orEmpty()
        nsh = NshView(this)
        nsh.setErrorListener {
            if (!closed) setContentView(TextView(this).apply {
                text = "无法显示 DSH 界面。请重新打开应用。"
                gravity = Gravity.CENTER
            })
        }
        nsh.setParams(status())
        nsh.registerComponent("dsh.browser") { BrowserHost().also { browserHost = it; it.sync() } }
        nsh.handle("dsh.open") { _, reply -> open(reply) }
        nsh.handle("dsh.switch") { data, reply ->
            val options = data as? Map<*, *>
            when (options?.get("mode")) {
                "local" -> switch(Mode.LOCAL, "", reply)
                "remote" -> switch(Mode.REMOTE, options["address"] as? String ?: "", reply)
                else -> fail(reply, "无效的引擎类型。")
            }
        }
        nsh.handle("dsh.reload") { _, reply ->
            if (!busy) active?.reload()
            reply.resolve(null)
        }
        setContentView(nsh)
        nsh.loadAssetBundle("nsh")
    }

    private fun status(): Map<String, Any> = mapOf(
        "mode" to if (mode == Mode.LOCAL) "local" else "remote",
        "remoteAddress" to remoteAddress,
        "localAddress" to localAddress,
        "busy" to busy,
        "initializing" to initializing,
        "percent" to percent,
        "message" to message,
        "error" to error,
        "page" to (active?.status?.name?.lowercase() ?: "none"),
        "pageError" to (active?.error?.takeIf { active?.status == LoadStatus.FAILED } ?: ""),
    )

    private fun publish() { if (!closed) nsh.send("dsh.status", status()) }

    private fun update(block: () -> Unit) = runOnUiThread { if (!closed) block() }

    private fun open(reply: NshHostReply) {
        if (busy) {
            fail(reply, "引擎正在切换，请稍候。")
            return
        }
        error = ""
        if (mode == Mode.REMOTE) {
            if (remoteAddress.isBlank()) {
                message = "远程引擎未配置"
            } else {
                replaceActive(newPage(remoteAddress, Mode.REMOTE, verify = false))
            }
            publish()
            reply.resolve(null)
            return
        }
        start { result ->
            busy = false
            initializing = false
            message = ""
            result.onSuccess { url ->
                localAddress = savedAddress(url)
                replaceActive(newPage(url, Mode.LOCAL, verify = false))
            }.onFailure { error = it.message.orEmpty() }
            publish()
            reply.resolve(null)
        }
    }

    private fun start(finished: (Result<String>) -> Unit) {
        busy = true
        initializing = true
        percent = 0
        message = "正在检查运行时…"
        publish()
        worker.execute {
            var stage = "checking"
            var last: Pair<String, Int>? = null
            val result = try {
                val url = engine.start { step, progress ->
                    stage = step
                    if (last != (step to progress)) {
                        last = step to progress
                        notification.update(step, progress)
                        update {
                            percent = progress.coerceIn(percent, 100)
                            message = when (step) {
                                "downloading" -> "正在下载运行时…"
                                "extracting" -> "正在解压运行时…"
                                "starting", "ready" -> "正在启动本地引擎…"
                                else -> "正在检查运行时…"
                            }
                            publish()
                        }
                    }
                }
                localRunning = true
                Result.success(url)
            } catch (failure: Exception) {
                notification.fail()
                val text = when (stage) {
                    "downloading" -> "运行时下载或校验失败。检查网络和可用空间后重试。"
                    "extracting" -> "运行时解压失败。检查可用空间后重试。"
                    "starting" -> "本地引擎未能启动。请重试。"
                    else -> "无法准备本地运行时。请重试。"
                }
                Result.failure(IllegalStateException(text, failure))
            }
            update { finished(result) }
        }
    }

    private fun switch(target: Mode, input: String, reply: NshHostReply) {
        if (busy) {
            fail(reply, "引擎正在切换，请稍候。")
            return
        }
        if (target == Mode.LOCAL && mode == Mode.LOCAL && active != null) {
            reply.resolve(null)
            return
        }
        if (target == Mode.REMOTE) {
            val url = try { parseRemote(input) } catch (failure: IllegalArgumentException) {
                fail(reply, failure.message.orEmpty())
                return
            }
            stage(url, target, reply)
        } else {
            start { result ->
                initializing = false
                result.onSuccess { stage(it, target, reply) }
                    .onFailure { finishFailure(reply, it.message.orEmpty()) }
            }
        }
    }

    private fun stage(url: String, target: Mode, reply: NshHostReply) {
        busy = true
        message = if (target == Mode.LOCAL) "正在加载本地网页…" else "正在加载远程网页…"
        val page = BrowserPage(url, target == Mode.LOCAL, verifyEnginePage = true, onChanged = { candidate ->
            if (pending === candidate && !committing && candidate.status != LoadStatus.LOADING) {
                commit(candidate, target, reply)
            }
        }, launchFilePicker = { _, _ -> false })
        pending = page
        browserHost?.attach(page)
        publish()
    }

    private fun commit(page: BrowserPage, target: Mode, reply: NshHostReply) {
        committing = true
        val previousMode = mode
        val nextAddress = if (target == Mode.REMOTE) savedAddress(page.launchUrl) else remoteAddress
        val loadError = page.error.takeIf { page.status == LoadStatus.FAILED }
        message = if (loadError == null) "正在切换引擎…" else "正在恢复原引擎…"
        publish()
        worker.execute {
            var stoppedLocal = false
            var failureMessage = ""
            var restored: String? = null
            try {
                if (loadError != null) error(loadError)
                if (target == Mode.REMOTE) CookieManager.getInstance().flush()
                if (target == Mode.REMOTE && localRunning) {
                    check(engine.stop()) { "本地引擎尚未停止，请重试。" }
                    localRunning = false
                    stoppedLocal = true
                }
                check(preferences.saveEngineSelection(target.name, nextAddress)) {
                    "无法保存引擎设置，请重试。"
                }
            } catch (failure: Exception) {
                failureMessage = if (failure is IllegalStateException) failure.message.orEmpty() else "无法切换引擎，请重试。"
                if (target == Mode.LOCAL && previousMode == Mode.REMOTE && localRunning) {
                    if (runCatching { engine.stop() }.getOrDefault(false)) localRunning = false
                }
                if (stoppedLocal) {
                    restored = runCatching { engine.start { _, _ -> } }.getOrNull()
                    localRunning = restored != null
                }
            }
            update {
                committing = false
                pending = null
                if (failureMessage.isEmpty()) {
                    mode = target
                    remoteAddress = nextAddress
                    localAddress = if (target == Mode.LOCAL) savedAddress(page.launchUrl) else ""
                    // Keep the verified WebView and its authenticated session when presenting it.
                    replaceActive(page)
                    busy = false
                    message = ""
                    error = ""
                    publish()
                    reply.resolve(null)
                } else {
                    page.release()
                    if (stoppedLocal) {
                        localAddress = restored?.let(::savedAddress).orEmpty()
                        replaceActive(restored?.let { newPage(it, Mode.LOCAL, verify = false) })
                    }
                    val text = if (stoppedLocal && restored == null) "$failureMessage 本地引擎恢复失败，请返回首页重试。" else failureMessage
                    finishFailure(reply, text)
                }
            }
        }
    }

    private fun newPage(url: String, mode: Mode, verify: Boolean) =
        BrowserPage(url, mode == Mode.LOCAL, verify, onChanged = { if (it === active) publish() },
            launchFilePicker = ::pickFile)

    private fun replaceActive(page: BrowserPage?) {
        active?.release()
        active = page
        if (page != null) {
            page.onChanged = { if (it === active) publish() }
            page.launchFilePicker = ::pickFile
        }
        browserHost?.sync()
    }

    private fun finishFailure(reply: NshHostReply, message: String) {
        busy = false
        initializing = false
        this.message = ""
        publish()
        fail(reply, message)
    }

    // Domain failures are data so that the TSX app can display their messages verbatim.
    private fun fail(reply: NshHostReply, message: String) { reply.resolve(mapOf("error" to message)) }

    private fun pickFile(page: BrowserPage, intent: Intent): Boolean {
        if (pickerPage != null || page !== active) return false
        return try {
            startActivityForResult(intent, FILE_PICKER)
            pickerPage = page
            true
        } catch (_: android.content.ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    @Deprecated("Activity result bridge for the WebView file chooser")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != FILE_PICKER) return
        val page = pickerPage
        pickerPage = null
        val results = if (resultCode == RESULT_OK) {
            val uris = data?.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri } }
                ?: listOfNotNull(data?.data)
            uris.filterNotNull().filter { uri ->
                uri.scheme == ContentResolver.SCHEME_CONTENT && checkUriPermission(
                    uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
                ) == PackageManager.PERMISSION_GRANTED
            }.takeIf { it.isNotEmpty() }?.toTypedArray()
        } else null
        page?.finishFileSelection(results)
    }

    @Deprecated("Uses the Activity back dispatcher available to API 26 hosts")
    override fun onBackPressed() {
        if (!nsh.handleBack()) super.onBackPressed()
    }

    override fun onDestroy() {
        closed = true
        pending?.release()
        active?.release()
        nsh.destroy()
        worker.execute { engine.stop() }
        worker.shutdown()
        super.onDestroy()
    }

    private inner class BrowserHost : NshComponent {
        private var visible = false
        private val frame = object : FrameLayout(this@MainActivity) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean = visible && super.dispatchTouchEvent(event)
        }

        override fun view() = frame

        override fun setProp(name: String, value: Any?) {
            if (name != "visible") return
            visible = value == true
            active?.setInteractive(visible)
        }

        fun attach(page: BrowserPage) = page.attach(frame)

        fun sync() {
            active?.let {
                attach(it)
                it.setInteractive(visible)
            }
            pending?.let(::attach)
        }

        override fun destroy() {
            if (browserHost !== this) return
            active?.release()
            pending?.release()
            browserHost = null
        }
    }

    private companion object {
        const val FILE_PICKER = 200
    }
}

private fun parseRemote(input: String): String {
    require(input.isNotBlank()) { "请输入远程引擎地址。" }
    val uri = runCatching { URI(input.trim()) }.getOrNull()
    require(uri != null && uri.scheme.equals("https", true) && uri.host != null && uri.rawUserInfo == null &&
        (uri.port == -1 || uri.port in 1..65535)) { "请输入完整的 HTTPS 地址，地址中不能包含用户名或密码。" }
    return uri.toString()
}

private fun savedAddress(url: String) = url.substringBefore('#').substringBefore('?')
