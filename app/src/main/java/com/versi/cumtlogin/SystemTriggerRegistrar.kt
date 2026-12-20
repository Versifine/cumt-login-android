package com.versi.cumtlogin

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat

object SystemTriggerRegistrar {
    const val ACTION_WIFI_AVAILABLE = "com.versi.cumtlogin.ACTION_WIFI_AVAILABLE"
    const val ACTION_PORTAL_DETECTED = "com.versi.cumtlogin.ACTION_PORTAL_DETECTED"
    const val ACTION_REVIVE_WATCHER = "com.versi.cumtlogin.ACTION_REVIVE_WATCHER"

    const val JOB_ID_WIFI_PERSIST = 3001
    const val JOB_ID_REVIVE = 3002
    const val WIFI_JOB_COOLDOWN_MS = 15 * 60 * 1_000L

    private const val REQ_WIFI = 1001
    private const val REQ_PORTAL = 1002
    private const val REQ_REVIVE = 1003

    private fun pendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context.applicationContext, NetworkTriggerReceiver::class.java).apply {
            this.action = action
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context.applicationContext, requestCode, intent, flags)
    }

    private fun revivePendingIntent(context: Context): PendingIntent {
        val intent = Intent(context.applicationContext, ReviveReceiver::class.java).apply {
            action = ACTION_REVIVE_WATCHER
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            REQ_REVIVE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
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
        scheduleWifiJob(app)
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
        cancelReviveAlarm(app)
        cancelJobs(app)
    }

    fun scheduleWifiJob(context: Context, minLatencyMs: Long = WIFI_JOB_COOLDOWN_MS) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        val component = ComponentName(app, CampusWifiJobService::class.java)

        val job = try {
            val builder = JobInfo.Builder(JOB_ID_WIFI_PERSIST, component)
                .setPersisted(true)
                .setMinimumLatency(minLatencyMs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val wifiReq = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                builder.setRequiredNetwork(wifiReq)
            } else {
                builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            }
            builder.build()
        } catch (_: IllegalArgumentException) {
            JobInfo.Builder(JOB_ID_WIFI_PERSIST, component)
                .setPersisted(true)
                .setMinimumLatency(minLatencyMs)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .build()
        }

        try {
            scheduler.schedule(job)
        } catch (_: Exception) {
        }
    }

    fun scheduleRevive(context: Context, delayMs: Long = 1_500L) {
        val app = context.applicationContext
        // 通道 1：AlarmManager（无需精确闹钟权限，Doze 下也可触发）
        try {
            val am = app.getSystemService(AlarmManager::class.java)
            am?.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs,
                revivePendingIntent(app),
            )
        } catch (_: Exception) {
        }
        // 通道 2：一次性短延迟 JobScheduler 拉活任务
        try {
            val scheduler = app.getSystemService(JobScheduler::class.java)
            val component = ComponentName(app, CampusWifiJobService::class.java)
            val reviveJob = JobInfo.Builder(JOB_ID_REVIVE, component)
                .setMinimumLatency(delayMs)
                .setOverrideDeadline(delayMs + 3_500L)
                .build()
            scheduler?.schedule(reviveJob)
        } catch (_: Exception) {
        }
    }

    private fun cancelReviveAlarm(context: Context) {
        try {
            val am = context.applicationContext.getSystemService(AlarmManager::class.java)
            am?.cancel(revivePendingIntent(context))
        } catch (_: Exception) {
        }
    }

    fun cancelJobs(context: Context) {
        try {
            val scheduler = context.applicationContext.getSystemService(JobScheduler::class.java)
            scheduler?.cancel(JOB_ID_WIFI_PERSIST)
            scheduler?.cancel(JOB_ID_REVIVE)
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
