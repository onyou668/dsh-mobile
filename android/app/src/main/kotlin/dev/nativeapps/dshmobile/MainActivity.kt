package dev.nativeapps.dshmobile

import android.app.Activity
import android.os.Bundle
import com.longbridge.nsh.NshView
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val engineThread = Executors.newSingleThreadExecutor()
    private lateinit var engine: LocalEngine
    private lateinit var surface: NshView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = LocalEngine(applicationContext)
        val notification = StartupNotification(this)
        surface = NshView(this)
        surface.setParams(mapOf("embeddedEngine" to true))
        surface.handle("dsh.start") { _, reply ->
            engineThread.execute {
                try {
                    var last: Pair<String, Int>? = null
                    val url = engine.start { stage, percent ->
                        val progress = stage to percent
                        if (last != progress) {
                            last = progress
                            notification.update(stage, percent)
                            surface.send("dsh.progress", mapOf("stage" to stage, "percent" to percent))
                        }
                    }
                    reply.resolve(url)
                } catch (_: Exception) {
                    notification.fail()
                    reply.reject("本机引擎启动失败")
                }
            }
        }
        surface.handle("dsh.stop") { _, reply ->
            engineThread.execute {
                engine.stop()
                reply.resolve(null)
            }
        }
        setContentView(surface)
        surface.loadAssetBundle("nsh")
    }

    override fun onDestroy() {
        surface.destroy()
        engineThread.execute(engine::stop)
        engineThread.shutdown()
        super.onDestroy()
    }
}
