package dev.nativeapps.dshmobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.Executors

internal enum class EngineMode { LOCAL, REMOTE }

internal data class MobileState(
    val mode: EngineMode = EngineMode.LOCAL,
    val draftMode: EngineMode = mode,
    val draftAddress: String = "",
    val localAddress: String = "",
    val message: String = "",
    val error: String = "",
    val settings: Boolean = false,
    val busy: Boolean = true,
    val initializing: Boolean = true,
    val percent: Int = 0,
    val browser: BrowserPage? = null,
    val pending: BrowserPage? = null,
)

class MainActivity : ComponentActivity() {
    private var state by mutableStateOf(MobileState())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var engine: LocalEngine
    private lateinit var notification: StartupNotification
    private val preferences by lazy { getSharedPreferences("engine-settings", MODE_PRIVATE) }
    private var remoteAddress = ""
    private var localRunning = false // Owned by the worker.
    private var committingSwitch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = LocalEngine(applicationContext)
        notification = StartupNotification(this)
        setContent {
            MobileScreen(state, ::openSettings, ::closeSettings,
                { if (!state.busy) state = state.copy(draftMode = it, error = "") },
                { if (!state.busy) state = state.copy(draftAddress = it, error = "") },
                ::saveSettings, { if (!state.busy) openEngine() }, ::finishSwitch)
        }
        worker.execute {
            val (mode, address) = readSettings()
            update {
                remoteAddress = address
                state = state.copy(mode = mode, draftMode = mode, draftAddress = address)
                openEngine()
            }
        }
    }

    private fun update(block: () -> Unit) = runOnUiThread {
        if (!isDestroyed) block()
    }

    private fun openSettings() {
        if (!state.busy) state = state.copy(settings = true, draftMode = state.mode, draftAddress = remoteAddress, error = "")
    }

    private fun closeSettings() {
        if (!state.busy) state = state.copy(settings = false, error = "")
    }

    private fun openEngine() {
        if (state.mode == EngineMode.REMOTE) {
            state = state.copy(browser = remoteAddress.takeIf { it.isNotBlank() }?.let { BrowserPage(it) }, busy = false, initializing = false,
                message = if (remoteAddress.isBlank()) "远程引擎未配置" else "", error = "")
            return
        }
        state = state.copy(busy = true, initializing = true, percent = 0, error = "")
        worker.execute {
            try {
                val url = startLocal()
                update { state = state.copy(browser = BrowserPage(url, localEngine = true), localAddress = savedAddress(URI(url)),
                    busy = false, initializing = false) }
            } catch (failure: EngineStartFailure) {
                update { state = state.copy(busy = false, initializing = false, error = failure.message.orEmpty()) }
            }
        }
    }

    private fun startLocal(): String {
        var stage = "checking"
        try {
            var last: Pair<String, Int>? = null
            return engine.start { step, percent ->
                stage = step
                val progress = step to percent
                if (last != progress) {
                    last = progress
                    notification.update(step, percent)
                    update {
                        if (state.initializing && percent >= state.percent) {
                            val message = when (step) {
                                "downloading" -> ""
                                "extracting" -> "正在解压运行时…"
                                "starting", "ready" -> "正在启动中"
                                else -> "正在检查运行时…"
                            }
                            state = state.copy(percent = percent, message = message)
                        }
                    }
                }
            }.also { localRunning = true }
        } catch (failure: Exception) {
            notification.fail()
            throw EngineStartFailure(when (stage) {
                "downloading" -> "运行时下载或校验失败。检查网络和可用空间后重试。"
                "extracting" -> "运行时解压失败。检查可用空间后重试。"
                "starting" -> "本地引擎未能启动。请重试。"
                else -> "无法准备本地运行时。请重试。"
            }, failure)
        }
    }

    private fun stopLocal() {
        check(engine.stop()) { "本地引擎尚未停止，请重试。" }
        localRunning = false
    }

    private fun saveSettings() {
        if (state.busy) return
        val target = state.draftMode
        if (target == EngineMode.REMOTE) {
            val address = try { parseRemote(state.draftAddress) } catch (failure: IllegalArgumentException) {
                state = state.copy(error = failure.message.orEmpty())
                return
            }
            state = state.copy(busy = true, error = "", message = "正在加载远程网页…",
                pending = BrowserPage(address.toString(), verifyEnginePage = true))
            return
        }
        if (state.mode == EngineMode.LOCAL && state.browser != null) {
            closeSettings()
            return
        }
        state = state.copy(busy = true, initializing = true, percent = 0, error = "", message = "正在检查运行时…")
        worker.execute {
            try {
                val url = startLocal()
                update {
                    state = state.copy(initializing = false, message = "正在加载本地网页…",
                        pending = BrowserPage(url, localEngine = true, verifyEnginePage = true))
                }
            } catch (failure: EngineStartFailure) {
                update { switchFailed(failure.message.orEmpty()) }
            }
        }
    }

    private fun finishSwitch(page: BrowserPage) {
        if (state.pending !== page || committingSwitch) return
        val target = state.draftMode
        val previousMode = state.mode
        val address = if (target == EngineMode.REMOTE) savedAddress(URI(page.launchUrl)) else remoteAddress
        val loadError = page.error.takeIf { page.status == LoadStatus.FAILED }
        if (loadError == null && page.status != LoadStatus.LOADED) return
        committingSwitch = true
        state = state.copy(message = if (loadError == null) "正在切换引擎…" else "正在恢复原引擎…")
        worker.execute {
            var stoppedLocal = false
            try {
                if (loadError != null) throw IllegalStateException(loadError)
                if (target == EngineMode.REMOTE && localRunning) {
                    stopLocal()
                    stoppedLocal = true
                }
                check(preferences.edit().putString("mode", target.name).putString("remote", address).commit()) {
                    "无法保存引擎设置，请重试。"
                }
                update {
                    remoteAddress = address
                    committingSwitch = false
                    state = state.copy(mode = target, settings = false, busy = false, pending = null, browser = page,
                        draftAddress = address, localAddress = if (target == EngineMode.LOCAL) savedAddress(URI(page.launchUrl)) else "",
                        message = "", error = "")
                }
            } catch (failure: IllegalStateException) {
                if (target == EngineMode.LOCAL && previousMode == EngineMode.REMOTE && localRunning) {
                    if (engine.stop()) localRunning = false
                }
                val restoredUrl = if (stoppedLocal) runCatching { startLocal() }.getOrNull() else null
                update {
                    if (stoppedLocal) state = state.copy(
                        browser = restoredUrl?.let { BrowserPage(it, localEngine = true) },
                        localAddress = restoredUrl?.let { savedAddress(URI(it)) }.orEmpty(),
                    )
                    val message = failure.message.orEmpty()
                    switchFailed(if (stoppedLocal && restoredUrl == null) "$message 本地引擎恢复失败，请返回首页重试。" else message)
                }
            }
        }
    }

    private fun switchFailed(message: String) {
        committingSwitch = false
        state = state.copy(pending = null, busy = false, initializing = false, message = "", error = message)
    }

    private fun readSettings(): Pair<EngineMode, String> {
        val mode = preferences.getString("mode", null)
        if (mode != null) return EngineMode.valueOf(mode) to preferences.getString("remote", "").orEmpty()
        val legacy = readLegacySettings() ?: return EngineMode.LOCAL to ""
        val previousMode = if (legacy.optString("mode") == "remote") EngineMode.REMOTE else EngineMode.LOCAL
        val original = legacy.optString("remoteAddress", if (previousMode == EngineMode.REMOTE) legacy.optString("address") else "")
        val address = runCatching { savedAddress(parseRemote(original)) }.getOrDefault("")
        preferences.edit().putString("mode", previousMode.name).putString("remote", address).apply()
        return previousMode to address
    }

    private fun readLegacySettings(): JSONObject? {
        val directory = File(filesDir, "nsh/$packageName")
        val key = "dsh.connection.v1"
        var value = runCatching { JSONObject(File(directory, "storage.json").readText()).optString(key) }.getOrNull()
        val journal = File(directory, "storage.log")
        if (journal.isFile) {
            val lines = runCatching { journal.readText().substringBeforeLast('\n', "").lineSequence() }.getOrNull()
            for (line in lines.orEmpty()) {
                val entry = runCatching { JSONArray(line) }.getOrNull() ?: break
                when {
                    entry.optString(0) == "clear" -> value = null
                    entry.optString(1) != key -> continue
                    entry.optString(0) == "set" -> value = entry.optString(2)
                    entry.optString(0) == "remove" -> value = null
                }
            }
        }
        return value?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    override fun onDestroy() {
        worker.execute { engine.stop() }
        worker.shutdown()
        super.onDestroy()
    }
}

private fun parseRemote(input: String): URI {
    if (input.isBlank()) throw IllegalArgumentException("请输入远程引擎地址。")
    val uri = runCatching { URI(input.trim()) }.getOrNull()
    require(uri != null && uri.scheme.equals("https", true) && uri.host != null && uri.rawUserInfo == null &&
        (uri.port == -1 || uri.port in 1..65535)) { "请输入完整的 HTTPS 地址，地址中不能包含用户名或密码。" }
    return uri
}

private fun savedAddress(uri: URI): String = uri.toString().substringBefore('#').substringBefore('?')

private class EngineStartFailure(message: String, cause: Throwable) : Exception(message, cause)
