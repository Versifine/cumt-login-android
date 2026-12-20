package com.versi.cumtlogin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootAndUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val app = context.applicationContext
        if (!LoginStore.isWatcherEnabled(app)) return
        SystemTriggerRegistrar.registerSystemCallbacks(app)
        val started = SystemTriggerRegistrar.startWatcherService(app, CampusWatcherService.ACTION_START)
        LoginStore.appendLog(
            app,
            if (started) "开机/更新后已自动恢复监听服务。" else "开机/更新后已注册系统级 Wi-Fi 唤醒回调。",
        )
    }
}
