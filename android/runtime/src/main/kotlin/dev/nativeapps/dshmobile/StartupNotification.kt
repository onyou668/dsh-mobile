package dev.nativeapps.dshmobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

class StartupNotification(context: Context, activityClass: Class<out android.app.Activity>) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val openApp = PendingIntent.getActivity(
        context, 0, Intent(context, activityClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "本地引擎初始化", NotificationManager.IMPORTANCE_LOW))
    }

    fun update(stage: String, percent: Int) {
        val text = when (stage) {
            "checking" -> "正在检查运行时"
            "downloading" -> "正在下载文件系统"
            "extracting" -> "正在解压文件系统"
            "starting" -> "本地引擎正在启动"
            "ready" -> "本地引擎已就绪"
            else -> return
        }
        val downloadPercent = if (stage == "downloading") percent * 100 / 69 else null
        show(text, downloadPercent, stage != "ready")
    }

    fun fail() = show("本地引擎初始化失败，点此返回 App 重试", null)

    private fun show(text: String, percent: Int?, inProgress: Boolean = false) {
        if (!manager.areNotificationsEnabled()) return
        val notification = Notification.Builder(app, CHANNEL)
            .setSmallIcon(if (inProgress) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
            .setContentTitle("DSH Mobile · 本地引擎")
            .setContentText(if (percent == null) text else "$text · $percent%")
            .setContentIntent(openApp)
            .setOnlyAlertOnce(true)
            .setOngoing(inProgress)
            .setAutoCancel(!inProgress)
        if (percent != null) notification.setProgress(100, percent, false)
        try {
            manager.notify(10, notification.build())
        } catch (_: SecurityException) {
            // Notification access can change during startup.
        }
    }

    private companion object {
        const val CHANNEL = "local-engine-setup"
    }
}
