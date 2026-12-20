package com.versi.cumtlogin

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import androidx.core.content.ContextCompat

object SystemTriggerRegistrar {
    const val ACTION_WIFI_AVAILABLE = "com.versi.cumtlogin.ACTION_WIFI_AVAILABLE"
    const val ACTION_PORTAL_DETECTED = "com.versi.cumtlogin.ACTION_PORTAL_DETECTED"

    private const val REQ_WIFI = 1001
    private const val REQ_PORTAL = 1002

    private fun pendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context.applicationContext, NetworkTriggerReceiver::class.java).apply {
            this.action = action
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context.applicationContext, requestCode, intent, flags)
    }

    fun registerSystemCallbacks(context: Context) {
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val wifiRequest = CampusWifi.buildWifiListenRequest(captivePortalOnly = false)
        val portalRequest = CampusWifi.buildWifiListenRequest(captivePortalOnly = true)
        try {
            cm.registerNetworkCallback(wifiRequest, pendingIntent(app, ACTION_WIFI_AVAILABLE, REQ_WIFI))
            cm.registerNetworkCallback(portalRequest, pendingIntent(app, ACTION_PORTAL_DETECTED, REQ_PORTAL))
        } catch (_: Exception) {
        }
    }

    fun unregisterSystemCallbacks(context: Context) {
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            cm.unregisterNetworkCallback(pendingIntent(app, ACTION_WIFI_AVAILABLE, REQ_WIFI))
        } catch (_: Exception) {
        }
        try {
            cm.unregisterNetworkCallback(pendingIntent(app, ACTION_PORTAL_DETECTED, REQ_PORTAL))
        } catch (_: Exception) {
        }
    }

    fun startWatcherService(context: Context, action: String = CampusWatcherService.ACTION_START): Boolean {
        val app = context.applicationContext
        val intent = Intent(app, CampusWatcherService::class.java).apply {
            this.action = action
        }
        return try {
            ContextCompat.startForegroundService(app, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun stopWatcherService(context: Context) {
        val app = context.applicationContext
        unregisterSystemCallbacks(app)
        app.stopService(Intent(app, CampusWatcherService::class.java))
    }
}
