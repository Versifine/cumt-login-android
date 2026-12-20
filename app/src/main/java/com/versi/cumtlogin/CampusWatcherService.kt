package com.versi.cumtlogin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

class CampusWatcherService : Service() {
    companion object {
        const val ACTION_START = "com.versi.cumtlogin.WATCHER_START"
        const val ACTION_MANUAL_LOGIN = "com.versi.cumtlogin.WATCHER_MANUAL_LOGIN"
        const val ACTION_FORCE_LOGIN = "com.versi.cumtlogin.WATCHER_FORCE_LOGIN"
        const val ACTION_STOP = "com.versi.cumtlogin.WATCHER_STOP"

        private const val CHANNEL_ID = "cumt_watcher_silent"
        private const val NOTIFICATION_ID = 20261
        private const val UNLOCK_DEBOUNCE_MS = 90_000L
        private const val IPV4_WAIT_FALLBACK_MS = 1_500L

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val seenCampusHandles = Collections.synchronizedSet(mutableSetOf<Long>())
    private val pendingIpv4Handles = Collections.synchronizedSet(mutableSetOf<Long>())
    private val captivePortalHandles = Collections.synchronizedSet(mutableSetOf<Long>())
    private val activeWindowHandle = AtomicLong(-1L)
    private val windowSeq = AtomicLong(0L)

    @Volatile
    private var currentTask: Future<*>? = null

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var unlockReceiverRegistered = false

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_PRESENT) return
            val now = System.currentTimeMillis()
            if (now - LoginStore.getLastCheckMs(this@CampusWatcherService) < UNLOCK_DEBOUNCE_MS) return
            val wifi = CampusWifi.findActive(this@CampusWatcherService) ?: return
            triggerWindow(wifi.network, "亮屏解锁检查", windowMs = 10_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureNotificationChannel()
        promoteToForeground(LoginStore.getLastStatus(this))
        SystemTriggerRegistrar.registerSystemCallbacks(this)
        registerLiveNetworkCallback()
        registerUnlockReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP || !LoginStore.isWatcherEnabled(this)) {
            SystemTriggerRegistrar.unregisterSystemCallbacks(this)
            CampusWifi.clearTracked()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        promoteToForeground(LoginStore.getLastStatus(this))

        when (action) {
            ACTION_MANUAL_LOGIN -> runManualCheck(force = false)
            ACTION_FORCE_LOGIN -> runManualCheck(force = true)
            ACTION_START -> {
                val wifi = CampusWifi.findActive(this)
                if (wifi != null && seenCampusHandles.add(wifi.network.networkHandle)) {
                    CampusWifi.updateTracked(wifi)
                    triggerWindow(wifi.network, "服务启动检查")
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = applicationContext
        if (!LoginStore.isWatcherEnabled(app)) return
        LoginStore.appendLog(app, "检测到任务被划掉，已触发后台自救保护。")
        SystemTriggerRegistrar.registerSystemCallbacks(app)
        SystemTriggerRegistrar.scheduleRevive(app, delayMs = 1_500L)
    }

    override fun onDestroy() {
        isRunning = false
        windowSeq.incrementAndGet()
        currentTask?.cancel(true)
        mainHandler.removeCallbacksAndMessages(null)
        unregisterLiveNetworkCallback()
        unregisterUnlockReceiver()
        CampusWifi.clearTracked()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerLiveNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = cm
        val request = CampusWifi.buildWifiListenRequest(captivePortalOnly = false)

        val cb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) = handleNetworkUpdate(network, null, null)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    handleNetworkUpdate(network, caps, null)
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                    handleLinkProperties(network, linkProperties)
                override fun onLost(network: Network) = handleNetworkLost(network)
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = handleNetworkUpdate(network, null, null)
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    handleNetworkUpdate(network, caps, null)
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                    handleLinkProperties(network, linkProperties)
                override fun onLost(network: Network) = handleNetworkLost(network)
            }
        }
        networkCallback = cb
        try {
            cm.registerNetworkCallback(request, cb)
        } catch (_: Exception) {
        }
    }

    private fun unregisterLiveNetworkCallback() {
        val cb = networkCallback ?: return
        try {
            connectivityManager?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
        networkCallback = null
    }

    private fun registerUnlockReceiver() {
        if (unlockReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(unlockReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(unlockReceiver, filter)
        }
        unlockReceiverRegistered = true
    }

    private fun unregisterUnlockReceiver() {
        if (!unlockReceiverRegistered) return
        try {
            unregisterReceiver(unlockReceiver)
        } catch (_: Exception) {
        }
        unlockReceiverRegistered = false
    }

    private fun handleNetworkUpdate(
        network: Network,
        caps: NetworkCapabilities?,
        linkProperties: LinkProperties?,
    ) {
        val wifi = CampusWifi.inspectNetwork(this, network, caps, linkProperties) ?: return
        CampusWifi.updateTracked(wifi)
        val handle = network.networkHandle

        val isNewConnection = seenCampusHandles.add(handle)
        if (isNewConnection) {
            if (wifi.ipv4 != null) {
                pendingIpv4Handles.remove(handle)
                triggerWindow(network, "连接至 ${wifi.ssid}（IP 就绪）")
            } else {
                // DHCPv4 正在下发（通常 ~1 秒）：等 onLinkPropertiesChanged 拿到 10.x IP 的毫秒级瞬间立即触发，
                // 并加一个 1.5 秒保底定时防止极端情况下错过回调。
                pendingIpv4Handles.add(handle)
                mainHandler.postDelayed({
                    if (pendingIpv4Handles.remove(handle) && seenCampusHandles.contains(handle)) {
                        triggerWindow(network, "连接至 ${wifi.ssid}")
                    }
                }, IPV4_WAIT_FALLBACK_MS)
            }
            return
        }

        if (wifi.ipv4 != null && pendingIpv4Handles.remove(handle)) {
            triggerWindow(network, "连接至 ${wifi.ssid}（IP 就绪）")
            return
        }

        val hasValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        if (hasValidated) {
            captivePortalHandles.remove(handle)
            return
        }
        if (wifi.captivePortal && captivePortalHandles.add(handle)) {
            triggerWindow(network, "${wifi.ssid} 检测到认证门户")
        }
    }

    private fun handleLinkProperties(network: Network, linkProperties: LinkProperties) {
        val ipv4 = CampusWifi.extractIpv4(linkProperties) ?: return
        val handle = network.networkHandle
        val tracked = CampusWifi.getTracked(handle)
        val wifi = if (tracked != null) {
            tracked.copy(ipv4 = ipv4).also { CampusWifi.updateTracked(it) }
        } else {
            CampusWifi.inspectNetwork(this, network, null, linkProperties)?.also {
                CampusWifi.updateTracked(it)
            }
        } ?: return

        val wasWaitingIpv4 = pendingIpv4Handles.remove(handle)
        val isBrandNew = seenCampusHandles.add(handle)
        if (wasWaitingIpv4 || isBrandNew) {
            // IPv4 刚落盘即刻发包，全流程 ~150ms，抢在系统 Captive Portal 跳浏览器之前完成认证。
            triggerWindow(network, "连接至 ${wifi.ssid}（IP $ipv4 就绪）")
        }
    }

    private fun handleNetworkLost(network: Network) {
        val handle = network.networkHandle
        val wasCampus = seenCampusHandles.remove(handle)
        pendingIpv4Handles.remove(handle)
        captivePortalHandles.remove(handle)
        CampusWifi.removeTracked(handle)
        if (activeWindowHandle.compareAndSet(handle, -1L)) {
            windowSeq.incrementAndGet()
            currentTask?.cancel(true)
        }
        if (wasCampus) {
            LoginStore.setLastStatus(this, "待机中 · CUMT_Stu 已断开")
            updateNotification("待机中 · 等待连接 CUMT_Stu")
        }
    }

    private fun triggerWindow(
        network: Network,
        reason: String,
        windowMs: Long = PortalProtocol.TRIGGER_WINDOW_MS,
    ) {
        val handle = network.networkHandle
        val mySeq = windowSeq.incrementAndGet()
        activeWindowHandle.set(handle)
        currentTask?.cancel(true)

        currentTask = worker.submit {
            val wakeLock = acquireShortWakeLock(windowMs + 5_000L)
            try {
                updateNotification("正在认证 CUMT_Stu（30 秒窗口）…")
                val result = PortalClient.runLoginWindow(
                    context = this,
                    preferredNetwork = network,
                    reason = reason,
                    windowMs = windowMs,
                    shouldContinue = { windowSeq.get() == mySeq && activeWindowHandle.get() == handle },
                )
                updateNotification(result.message)
            } finally {
                activeWindowHandle.compareAndSet(handle, -1L)
                releaseWakeLock(wakeLock)
            }
        }
    }

    private fun runManualCheck(force: Boolean) {
        val mySeq = windowSeq.incrementAndGet()
        activeWindowHandle.set(-1L)
        currentTask?.cancel(true)
        currentTask = worker.submit {
            val wakeLock = acquireShortWakeLock(15_000L)
            try {
                updateNotification(if (force) "正在强制重试登录…" else "正在检查 CUMT_Stu 状态…")
                val res = try {
                    PortalClient.checkOnce(this, force = force)
                } catch (e: PortalException) {
                    val msg = e.message ?: "检查失败"
                    LoginStore.setLastStatus(this, msg)
                    LoginStore.appendLog(this, msg)
                    CheckResult(CheckOutcome.COOLDOWN, msg)
                }
                if (res.outcome != CheckOutcome.LOGGED_IN) {
                    LoginStore.appendLog(this, res.message)
                }
                if (windowSeq.get() == mySeq) {
                    updateNotification(res.message)
                }
            } finally {
                releaseWakeLock(wakeLock)
            }
        }
    }

    private fun acquireShortWakeLock(timeoutMs: Long): PowerManager.WakeLock? {
        return try {
            val pm = getSystemService(PowerManager::class.java) ?: return null
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cumtlogin:window").apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseWakeLock(wl: PowerManager.WakeLock?) {
        try {
            if (wl != null && wl.isHeld) wl.release()
        } catch (_: Exception) {
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "CUMT 自动登录监听",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "仅在连接 CUMT_Stu Wi-Fi 时 30 秒内自动触发登录（静音低打扰）"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val loginIntent = PendingIntent.getService(
            this,
            11,
            Intent(this, CampusWatcherService::class.java).setAction(ACTION_FORCE_LOGIN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_campus_wifi)
            .setContentTitle("CUMT_Stu 自动登录监听中")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, "立即登录", loginIntent)
            .build()
    }

    private fun promoteToForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }
}
