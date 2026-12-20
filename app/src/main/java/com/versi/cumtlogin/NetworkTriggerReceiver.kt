package com.versi.cumtlogin

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import java.util.concurrent.Executors

/**
 * 由 system_server（ConnectivityService）通过 PendingIntent 拉起。
 * 即使 App 后台进程被杀，Wi-Fi 连上 CUMT_Stu 或检测到 Captive Portal 时也能立即唤醒并登录。
 */
class NetworkTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (!LoginStore.isWatcherEnabled(app)) return

        val action = intent.action ?: return
        val network: Network? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK, Network::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(ConnectivityManager.EXTRA_NETWORK)
        }

        val reason = if (action == SystemTriggerRegistrar.ACTION_PORTAL_DETECTED) {
            "系统检测到认证页"
        } else {
            "系统事件：Wi-Fi 已连接"
        }

        // 若前台监听服务已存活，直接交给前台服务管理 30 秒窗口，避免重复触发。
        if (CampusWatcherService.isRunning) {
            return
        }

        // 进程曾被系统杀死：优先尝试重新拉起前台监听服务；同时在 goAsync 8 秒预算内直接完成一次快速登录兜底。
        SystemTriggerRegistrar.startWatcherService(app, CampusWatcherService.ACTION_START)

        val pending = goAsync()
        executor.execute {
            try {
                val wifi = CampusWifi.findActive(app, network) ?: return@execute
                PortalClient.runLoginWindow(
                    context = app,
                    preferredNetwork = wifi.network,
                    reason = reason,
                    windowMs = 8_000L,
                )
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val executor = Executors.newSingleThreadExecutor()
    }
}
