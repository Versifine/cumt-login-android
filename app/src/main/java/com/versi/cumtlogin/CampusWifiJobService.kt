package com.versi.cumtlogin

import android.app.job.JobParameters
import android.app.job.JobService
import java.util.concurrent.Executors

/**
 * 系统级 JobScheduler 兜底：
 * 1. JOB_ID_REVIVE：在任务卡片被划掉（onTaskRemoved）后 1.5 秒尝试自动拉活监听服务。
 * 2. JOB_ID_WIFI_PERSIST：持久化 Wi-Fi 守护任务，防止进程在后台被静默清理后长期失活。
 */
class CampusWifiJobService : JobService() {
    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        if (!LoginStore.isWatcherEnabled(app)) {
            SystemTriggerRegistrar.cancelJobs(app)
            return false
        }

        executor.execute {
            try {
                SystemTriggerRegistrar.registerSystemCallbacks(app)
                val wasRunning = CampusWatcherService.isRunning
                if (!wasRunning) {
                    val started = SystemTriggerRegistrar.startWatcherService(app, CampusWatcherService.ACTION_START)
                    if (params.jobId == SystemTriggerRegistrar.JOB_ID_REVIVE) {
                        LoginStore.appendLog(
                            app,
                            if (started) "后台自救成功：监听服务已自动恢复。" else "后台自救已重新注册系统 Wi-Fi 唤醒。",
                        )
                    } else if (started) {
                        LoginStore.appendLog(app, "系统守护任务已自动拉活监听服务。")
                    }
                }

                if (!CampusWatcherService.isRunning) {
                    val wifi = CampusWifi.findActive(app)
                    if (wifi != null) {
                        PortalClient.runLoginWindow(
                            context = app,
                            preferredNetwork = wifi.network,
                            reason = "JobScheduler 唤醒检查",
                            windowMs = 15_000L,
                        )
                    }
                }
            } catch (_: Exception) {
            } finally {
                if (params.jobId == SystemTriggerRegistrar.JOB_ID_WIFI_PERSIST && LoginStore.isWatcherEnabled(app)) {
                    SystemTriggerRegistrar.scheduleWifiJob(app, minLatencyMs = SystemTriggerRegistrar.WIFI_JOB_COOLDOWN_MS)
                }
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
