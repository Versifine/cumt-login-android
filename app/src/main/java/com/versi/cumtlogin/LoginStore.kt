package com.versi.cumtlogin

import android.content.Context
import android.content.Intent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LoginStore {
    const val ACTION_STATE_UPDATED = "com.versi.cumtlogin.STATE_UPDATED"

    private const val PREFS = "cumt_login_state"
    private const val KEY_ENABLED = "watcher_enabled"
    private const val KEY_EXCLUDE_RECENTS = "exclude_from_recents"
    private const val KEY_RETRY_AFTER = "retry_after_ms"
    private const val KEY_LAST_STATUS = "last_status"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_LOGS = "recent_logs"
    private const val MAX_LOG_LINES = 40

    private val lock = Any()

    private fun configFile(context: Context): File =
        File(context.applicationContext.filesDir, "config.json")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasConfig(context: Context): Boolean = synchronized(lock) {
        val file = configFile(context)
        if (!file.exists()) return false
        return try {
            PortalProtocol.decodeConfigJson(file.readText(Charsets.UTF_8))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun readConfig(context: Context): CampusConfig = synchronized(lock) {
        val file = configFile(context)
        if (!file.exists()) {
            throw PortalException("请先在应用内配置校园网账号和密码。", retryable = false)
        }
        val raw = try {
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            throw PortalException("无法读取本机账号配置。", retryable = false)
        }
        PortalProtocol.decodeConfigJson(raw)
    }

    fun readConfigOrNull(context: Context): CampusConfig? = try {
        readConfig(context)
    } catch (_: Exception) {
        null
    }

    fun writeConfig(context: Context, config: CampusConfig) = synchronized(lock) {
        val app = context.applicationContext
        val tmp = File(app.filesDir, ".config.json.tmp")
        val target = configFile(app)
        tmp.writeText(PortalProtocol.encodeConfigJson(config), Charsets.UTF_8)
        tmp.setReadable(false, false)
        tmp.setReadable(true, true)
        tmp.setWritable(false, false)
        tmp.setWritable(true, true)
        if (!tmp.renameTo(target)) {
            target.writeText(PortalProtocol.encodeConfigJson(config), Charsets.UTF_8)
            tmp.delete()
        }
        target.setReadable(false, false)
        target.setReadable(true, true)
        target.setWritable(false, false)
        target.setWritable(true, true)
        setRetryAfterMs(app, 0L)
        notifyUpdated(app)
    }

    fun isWatcherEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, true)

    fun setWatcherEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        notifyUpdated(context)
    }

    fun isExcludeFromRecents(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EXCLUDE_RECENTS, true)

    fun setExcludeFromRecents(context: Context, exclude: Boolean) {
        prefs(context).edit().putBoolean(KEY_EXCLUDE_RECENTS, exclude).apply()
        notifyUpdated(context)
    }

    fun getRetryAfterMs(context: Context): Long =
        prefs(context).getLong(KEY_RETRY_AFTER, 0L)

    fun setRetryAfterMs(context: Context, epochMs: Long) {
        prefs(context).edit().putLong(KEY_RETRY_AFTER, epochMs).apply()
    }

    fun getLastCheckMs(context: Context): Long =
        prefs(context).getLong(KEY_LAST_CHECK_MS, 0L)

    fun setLastCheckMs(context: Context, epochMs: Long) {
        prefs(context).edit().putLong(KEY_LAST_CHECK_MS, epochMs).apply()
    }

    fun getLastStatus(context: Context): String =
        prefs(context).getString(KEY_LAST_STATUS, "待机中（仅在连接 CUMT_Stu 时触发）").orEmpty()

    fun setLastStatus(context: Context, status: String) {
        prefs(context).edit().putString(KEY_LAST_STATUS, status).apply()
        notifyUpdated(context)
    }

    fun appendLog(context: Context, message: String) = synchronized(lock) {
        val app = context.applicationContext
        val ts = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
        val line = "[$ts] $message"
        val prev = prefs(app).getString(KEY_LOGS, "").orEmpty()
        val lines = prev.lines().filter { it.isNotBlank() }.toMutableList()
        lines.add(line)
        val trimmed = if (lines.size > MAX_LOG_LINES) lines.takeLast(MAX_LOG_LINES) else lines
        prefs(app).edit().putString(KEY_LOGS, trimmed.joinToString("\n")).apply()
        notifyUpdated(app)
    }

    fun getLogs(context: Context): String =
        prefs(context).getString(KEY_LOGS, "").orEmpty()

    private fun notifyUpdated(context: Context) {
        val intent = Intent(ACTION_STATE_UPDATED).setPackage(context.packageName)
        context.applicationContext.sendBroadcast(intent)
    }
}
