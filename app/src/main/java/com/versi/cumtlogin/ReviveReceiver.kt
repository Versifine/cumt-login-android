package com.versi.cumtlogin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 接收 onTaskRemoved 触发的延迟自救闹钟，在任务卡片被划掉后尝试拉活前台监听服务。
 */
class ReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SystemTriggerRegistrar.ACTION_REVIVE_WATCHER) return
        val app = context.applicationContext
        if (!LoginStore.isWatcherEnabled(app)) return
        SystemTriggerRegistrar.registerSystemCallbacks(app)
        SystemTriggerRegistrar.scheduleWifiJob(app)
        if (!CampusWatcherService.isRunning) {
            val started = SystemTriggerRegistrar.startWatcherService(app, CampusWatcherService.ACTION_START)
            if (started) {
                LoginStore.appendLog(app, "划掉后台后已通过自救闹钟自动恢复监听。")
            }
        }
    }
}
