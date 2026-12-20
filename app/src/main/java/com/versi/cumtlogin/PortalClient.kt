package com.versi.cumtlogin

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.charset.Charset
import java.util.concurrent.locks.ReentrantLock

enum class CheckOutcome {
    BUSY,
    NOT_ON_CAMPUS,
    ONLINE,
    COOLDOWN,
    LOGGED_IN,
}

data class CheckResult(
    val outcome: CheckOutcome,
    val message: String,
    val retryable: Boolean = false,
)

object PortalClient {
    private val checkLock = ReentrantLock()
    private val CONFIRM_POLL_DELAYS_MS = longArrayOf(150L, 350L, 700L, 1_000L)

    /**
     * 严格绑定至 Wi-Fi Network 对象发包（Proxy.NO_PROXY），绝不走 5G 移动数据或系统 HTTP 代理。
     */
    private fun httpGet(
        url: String,
        network: Network,
        params: Map<String, String>? = null,
        timeoutMs: Int = 5_000,
    ): String {
        val fullUrl = PortalProtocol.buildUrl(url, params)
        var conn: HttpURLConnection? = null
        return try {
            val target = URL(fullUrl)
            conn = network.openConnection(target, Proxy.NO_PROXY) as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.useCaches = false
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android)")
            conn.setRequestProperty("Referer", "${PortalProtocol.PORTAL}/")

            val code = conn.responseCode
            if (code !in 200..299) {
                throw PortalException("校园网认证服务器返回异常状态（HTTP $code）。")
            }
            val charsetName = parseCharset(conn.contentType) ?: "UTF-8"
            val charset = try {
                Charset.forName(charsetName)
            } catch (_: Exception) {
                Charsets.UTF_8
            }
            BufferedInputStream(conn.inputStream).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                val maxBytes = 1024 * 1024
                while (total < maxBytes) {
                    val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                String(out.toByteArray(), charset)
            }
        } catch (e: PortalException) {
            throw e
        } catch (_: Exception) {
            // 不输出原始异常，避免 URL 中的密码泄露到日志。
            throw PortalException("无法访问校园网认证服务器，稍后会重试。")
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseCharset(contentType: String?): String? {
        if (contentType == null) return null
        val match = Regex("""charset=([^\s;]+)""", RegexOption.IGNORE_CASE).find(contentType)
        return match?.groupValues?.get(1)?.trim('"', '\'')
    }

    fun queryPortalStatus(network: Network, timeoutMs: Int = 5_000): Map<String, String> {
        val body = httpGet(
            url = PortalProtocol.STATUS_URL,
            network = network,
            params = mapOf("callback" to "campus_status", "v" to System.nanoTime().toString()),
            timeoutMs = timeoutMs,
        )
        return PortalProtocol.parseJsonp(body)
    }

    private fun reportWifiOnline(context: Context, network: Network) {
        try {
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            // 立刻通知 ConnectivityService/NetworkMonitor 重新验证 wlan0：
            // 1. 抢先压掉 Captive Portal 跳浏览器；
            // 2. 在 5G 流量开启时立刻将默认路由从 5G 切回已认证的 CUMT_Stu。
            cm?.reportNetworkConnectivity(network, true)
        } catch (_: Exception) {
        }
    }

    private fun performLogin(
        context: Context,
        config: CampusConfig,
        status: Map<String, String>,
        wifi: ActiveCampusWifi,
        beforeSubmit: () -> Unit,
        timeoutMs: Int,
    ) {
        val fastInfo = PortalProtocol.extractFastClientInfo(status, fallbackIpv4 = wifi.ipv4)
        val (ip, mac) = fastInfo ?: run {
            val page = httpGet("${PortalProtocol.PORTAL}/", network = wifi.network, timeoutMs = timeoutMs)
            PortalProtocol.extractClientInfo(page, status, fallbackIpv4 = wifi.ipv4)
        }
        beforeSubmit()
        val reply = PortalProtocol.parseJsonp(
            httpGet(
                url = PortalProtocol.LOGIN_URL,
                network = wifi.network,
                params = linkedMapOf(
                    "c" to "Portal",
                    "a" to "login",
                    "callback" to "campus_login",
                    "login_method" to "1",
                    "user_account" to PortalProtocol.fullAccount(config),
                    "user_password" to config.password,
                    "wlan_user_ip" to ip,
                    "wlan_user_mac" to mac,
                    "wlan_ac_ip" to "",
                    "wlan_ac_name" to "",
                    "jsVersion" to "3.0",
                ),
                timeoutMs = timeoutMs,
            )
        )
        if (!PortalProtocol.isOnline(reply)) {
            throw PortalException(
                "登录被拒绝，请检查账号、密码和运营商；15 分钟后重试，重新保存账号或点强制重试可立即重试。",
                retryable = false,
            )
        }
        // 登录接口返回成功后立刻通知系统重测 Wi-Fi 连通性，抢在跳浏览器前翻绿。
        reportWifiOnline(context, wifi.network)

        for (delayMs in CONFIRM_POLL_DELAYS_MS) {
            Thread.sleep(delayMs)
            if (PortalProtocol.isOnline(queryPortalStatus(wifi.network, timeoutMs))) {
                reportWifiOnline(context, wifi.network)
                return
            }
        }
        throw PortalException("认证请求已提交，但未确认在线；稍后会重试。")
    }

    fun checkOnce(
        context: Context,
        preferredNetwork: Network? = null,
        force: Boolean = false,
        timeoutMs: Int = 5_000,
    ): CheckResult {
        if (!checkLock.tryLock()) {
            return CheckResult(CheckOutcome.BUSY, "已有登录检查正在进行，请稍候。", retryable = true)
        }
        try {
            val wifi = CampusWifi.findActive(context, preferredNetwork)
                ?: return CheckResult(CheckOutcome.NOT_ON_CAMPUS, "当前 Wi-Fi 未连接 CUMT_Stu，已跳过。")

            LoginStore.setLastCheckMs(context, System.currentTimeMillis())
            val status = queryPortalStatus(wifi.network, timeoutMs)
            if (PortalProtocol.isOnline(status)) {
                reportWifiOnline(context, wifi.network)
                LoginStore.setLastStatus(context, "已在线 · ${wifi.ssid}")
                return CheckResult(CheckOutcome.ONLINE, "校园网已在线（${wifi.ssid}）。")
            }

            val config = LoginStore.readConfig(context)
            val now = System.currentTimeMillis()
            if (!force && now < LoginStore.getRetryAfterMs(context)) {
                return CheckResult(CheckOutcome.COOLDOWN, "处于失败冷却期；点「强制重试」或重新保存账号可立即重试。")
            }

            val startMs = SystemClock.elapsedRealtime()
            performLogin(
                context = context,
                config = config,
                status = status,
                wifi = wifi,
                beforeSubmit = {
                    LoginStore.setRetryAfterMs(context, System.currentTimeMillis() + PortalProtocol.COOLDOWN_MS)
                },
                timeoutMs = timeoutMs,
            )
            val costMs = SystemClock.elapsedRealtime() - startMs
            LoginStore.setRetryAfterMs(context, 0L)
            LoginStore.setLastStatus(context, "已自动登录 · ${wifi.ssid}（${costMs}ms）")
            LoginStore.appendLog(context, "校园网自动登录成功，已确认在线（${wifi.ssid}，耗时 ${costMs}ms）。")
            return CheckResult(CheckOutcome.LOGGED_IN, "校园网自动登录成功，已确认在线。")
        } finally {
            checkLock.unlock()
        }
    }

    /**
     * 连上 CUMT_Stu 后的 30 秒触发窗口：
     * 首次立即尝试，初期采用 250ms -> 500ms -> 1s -> 2s -> 3s 快速退避，
     * 抢在系统弹出 Captive Portal 浏览器之前完成登录；一旦上线、断开、非重试错误或满 30 秒即停止。
     */
    fun runLoginWindow(
        context: Context,
        preferredNetwork: Network? = null,
        reason: String,
        windowMs: Long = PortalProtocol.TRIGGER_WINDOW_MS,
        shouldContinue: () -> Boolean = { true },
    ): CheckResult {
        val deadline = SystemClock.elapsedRealtime() + windowMs
        var attempt = 0
        var hadTransientError = false
        var lastMessage = "连接 CUMT_Stu 后 30 秒内未能完成自动登录，已停止重试。"

        LoginStore.appendLog(context, "触发自动登录检查（$reason）")

        while (shouldContinue()) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break

            val reqTimeout = remaining.coerceIn(1_200L, 4_000L).toInt()
            try {
                val res = checkOnce(
                    context = context,
                    preferredNetwork = preferredNetwork,
                    force = false,
                    timeoutMs = reqTimeout,
                )
                when (res.outcome) {
                    CheckOutcome.ONLINE,
                    CheckOutcome.LOGGED_IN,
                    CheckOutcome.NOT_ON_CAMPUS,
                    CheckOutcome.COOLDOWN -> {
                        if (res.outcome != CheckOutcome.LOGGED_IN) {
                            LoginStore.appendLog(context, res.message)
                        }
                        return res
                    }
                    CheckOutcome.BUSY -> {
                        lastMessage = res.message
                    }
                }
            } catch (e: PortalException) {
                lastMessage = e.message ?: lastMessage
                if (!e.retryable) {
                    LoginStore.setLastStatus(context, "登录失败 · ${lastMessage.take(24)}")
                    LoginStore.appendLog(context, lastMessage)
                    return CheckResult(CheckOutcome.COOLDOWN, lastMessage, retryable = false)
                }
                hadTransientError = true
            } catch (_: Exception) {
                hadTransientError = true
            }

            val leftAfter = deadline - SystemClock.elapsedRealtime()
            if (leftAfter <= 0L || !shouldContinue()) break
            val delays = PortalProtocol.FAST_RETRY_DELAYS_MS
            val sleepMs = delays[attempt.coerceAtMost(delays.lastIndex)]
            attempt++
            try {
                Thread.sleep(minOf(sleepMs, leftAfter))
            } catch (_: InterruptedException) {
                break
            }
        }

        if (hadTransientError) {
            val timeoutMsg = "$lastMessage（已达 30 秒触发窗口上限，已停止重试）"
            LoginStore.setLastStatus(context, "30 秒内未完成登录")
            LoginStore.appendLog(context, timeoutMsg)
            return CheckResult(CheckOutcome.NOT_ON_CAMPUS, timeoutMsg, retryable = false)
        }
        return CheckResult(CheckOutcome.NOT_ON_CAMPUS, "触发窗口已结束。")
    }
}
