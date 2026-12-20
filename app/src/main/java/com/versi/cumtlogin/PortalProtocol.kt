package com.versi.cumtlogin

import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class CampusConfig(
    val username: String,
    val password: String,
    val operator: String,
)

class PortalException(
    message: String,
    val retryable: Boolean = true,
) : Exception(message)

object PortalProtocol {
    const val PORTAL = "http://10.2.5.251"
    const val STATUS_URL = "$PORTAL/drcom/chkstatus"
    const val LOGIN_URL = "$PORTAL:801/eportal/"
    const val TRIGGER_WINDOW_MS = 30_000L
    const val RETRY_INTERVAL_MS = 3_000L
    const val COOLDOWN_MS = 900_000L
    val FAST_RETRY_DELAYS_MS: LongArray = longArrayOf(250L, 500L, 1_000L, 2_000L, 3_000L)

    val OPERATORS: LinkedHashMap<String, String> = linkedMapOf(
        "中国电信" to "@telecom",
        "中国移动" to "@cmcc",
        "中国联通" to "@unicom",
        "校园网" to "",
    )

    // 仅匹配 CUMT_Stu Wi-Fi（兼容横线/无分隔符写法，排除 CUMT_Tec 等其他网络）。
    val TARGET_SSIDS: Set<String> = setOf("cumt_stu", "cumt-stu", "cumtstu")

    private val JSONP_RE = Regex("""^[\w$]+\s*\(\s*(\{.*\})\s*\)\s*;?$""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val MAC_RE = Regex("""^[0-9a-fA-F]{12}$""")

    fun normalizeSsid(raw: String?): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        val unquoted = if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed.substring(1, trimmed.length - 1).trim()
        } else {
            trimmed
        }
        if (unquoted.isEmpty() || unquoted.equals("<unknown ssid>", ignoreCase = true)) {
            return null
        }
        return unquoted
    }

    fun isTargetSsid(raw: String?): Boolean {
        val ssid = normalizeSsid(raw) ?: return false
        return ssid.lowercase() in TARGET_SSIDS
    }

    fun validateConfig(username: String, password: String, operator: String): CampusConfig {
        val cleanUser = username.trim()
        if (cleanUser.isEmpty() || password.isEmpty() || operator !in OPERATORS) {
            throw PortalException("请完整填写账号、密码和运营商。", retryable = false)
        }
        if ((cleanUser + password).any { it.code < 32 }) {
            throw PortalException("账号或密码包含无效控制字符。", retryable = false)
        }
        return CampusConfig(cleanUser, password, operator)
    }

    fun fullAccount(config: CampusConfig): String {
        val user = config.username.trim()
        return if ("@" in user) user else user + (OPERATORS[config.operator] ?: "")
    }

    fun buildUrl(base: String, params: Map<String, String>? = null): String {
        if (params.isNullOrEmpty()) return base
        val query = params.entries.joinToString("&") { (k, v) ->
            "${urlEncode(k)}=${urlEncode(v)}"
        }
        return "$base?$query"
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun parseJsonp(text: String): Map<String, String> {
        val trimmed = text.trim()
        val jsonBody = if (trimmed.startsWith("{")) {
            trimmed
        } else {
            val match = JSONP_RE.matchEntire(trimmed)
                ?: throw PortalException("认证服务器返回了无法识别的数据。")
            match.groupValues[1]
        }
        val map = parseJsonObject(jsonBody)
            ?: throw PortalException("认证服务器返回了无法识别的数据。")
        val result = map["result"]
        if (result !in setOf("0", "1", "ok")) {
            throw PortalException("认证服务器没有返回有效的登录状态。")
        }
        return map
    }

    fun isOnline(status: Map<String, String>): Boolean =
        status["result"] in setOf("1", "ok")

    fun isCampusIpv4(ip: String?): Boolean {
        if (ip.isNullOrBlank()) return false
        val parts = ip.trim().split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return octets[0] == 10
    }

    /**
     * 快速路径：当 10.2.5.251/drcom/chkstatus 已明确返回 ss6=10.2.5.251 与本机 10.x IP（或已从网卡 LinkProperties 取得 10.x IP）时，
     * 省去一次额外 GET 首页的往返，把整次登录压到 ~150ms，抢在系统 Captive Portal 跳浏览器之前完成认证。
     */
    fun extractFastClientInfo(
        status: Map<String, String>,
        fallbackIpv4: String? = null,
    ): Pair<String, String>? {
        val serverIp = status["ss6"]?.trim()
        val hasPortalProof = serverIp == "10.2.5.251" || !status["v46ip"].isNullOrBlank() || !status["v4ip"].isNullOrBlank()
        if (!hasPortalProof) return null
        val candidates = listOf(status["v4ip"], status["v46ip"], status["ss5"], fallbackIpv4)
        val rawIp = candidates.firstOrNull { !it.isNullOrBlank() }?.trim() ?: return null
        if (!isValidIpv4(rawIp) || !isCampusIpv4(rawIp)) return null
        val rawMac = (status["olmac"].takeUnless { it.isNullOrBlank() } ?: "000000000000")
            .replace(":", "")
            .replace("-", "")
        val mac = if (MAC_RE.matches(rawMac)) rawMac else "000000000000"
        return rawIp to mac
    }

    fun extractClientInfo(
        page: String,
        status: Map<String, String>,
        fallbackIpv4: String? = null,
    ): Pair<String, String> {
        if (!page.contains("Dr.COM")) {
            throw PortalException("当前地址没有返回 Dr.COM 校园网认证页。")
        }
        fun variable(name: String): String {
            val re = Regex("""\b${Regex.escape(name)}\s*=\s*['"]([^'"]*)['"]""")
            return re.find(page)?.groupValues?.get(1).orEmpty()
        }

        val candidates = listOf(status["v4ip"], status["ss5"], variable("v4ip"), fallbackIpv4)
        val rawIp = candidates.firstOrNull { !it.isNullOrBlank() }?.trim()
            ?: throw PortalException("无法从认证页取得当前校园网 IP。")
        if (!isValidIpv4(rawIp)) {
            throw PortalException("无法从认证页取得当前校园网 IP。")
        }
        if (!isCampusIpv4(rawIp)) {
            throw PortalException("当前 IP 不属于校园网。", retryable = false)
        }

        val rawMac = (status["olmac"].takeUnless { it.isNullOrBlank() }
            ?: variable("olmac").takeUnless { it.isBlank() }
            ?: "000000000000")
            .replace(":", "")
            .replace("-", "")
        val mac = if (MAC_RE.matches(rawMac)) rawMac else "000000000000"
        return rawIp to mac
    }

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        if (parts.any { it.isEmpty() || it.length > 3 || it.any { ch -> !ch.isDigit() } }) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return try {
            InetAddress.getByName(ip) is Inet4Address
        } catch (_: Exception) {
            false
        }
    }

    fun encodeConfigJson(config: CampusConfig): String =
        buildString {
            append("{\n")
            append("  \"username\": \"").append(jsonEscape(config.username)).append("\",\n")
            append("  \"password\": \"").append(jsonEscape(config.password)).append("\",\n")
            append("  \"operator\": \"").append(jsonEscape(config.operator)).append("\"\n")
            append("}\n")
        }

    fun decodeConfigJson(raw: String): CampusConfig {
        val map = parseJsonObject(raw.trim())
            ?: throw PortalException("请先在应用内配置校园网账号和密码。", retryable = false)
        return validateConfig(
            username = map["username"].orEmpty(),
            password = map["password"].orEmpty(),
            operator = map["operator"].orEmpty(),
        )
    }

    private fun jsonEscape(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    /**
     * 轻量严格 JSON 对象解析器（零外部依赖，兼容 Android 运行时与纯 JVM 单测）。
     * 将顶层字段转换为字符串映射，跳过嵌套对象/数组的值。
     */
    internal fun parseJsonObject(src: String): Map<String, String>? {
        val p = JsonParser(src)
        val obj = p.parseObject() ?: return null
        p.skipWs()
        if (!p.eof()) return null
        return obj
    }

    private class JsonParser(private val s: String) {
        private var i = 0

        fun eof(): Boolean = i >= s.length

        fun skipWs() {
            while (i < s.length && s[i] in " \t\r\n") i++
        }

        fun parseObject(): Map<String, String>? {
            skipWs()
            if (i >= s.length || s[i] != '{') return null
            i++
            val result = LinkedHashMap<String, String>()
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++
                return result
            }
            while (true) {
                skipWs()
                val key = parseString() ?: return null
                skipWs()
                if (i >= s.length || s[i] != ':') return null
                i++
                skipWs()
                val value = parseValue() ?: return null
                if (value.isScalar) {
                    result[key] = value.text
                }
                skipWs()
                if (i >= s.length) return null
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return result
                    }
                    else -> return null
                }
            }
        }

        private data class ParsedValue(val text: String, val isScalar: Boolean)

        private fun parseValue(): ParsedValue? {
            skipWs()
            if (i >= s.length) return null
            return when (s[i]) {
                '"' -> parseString()?.let { ParsedValue(it, true) }
                '{' -> if (parseObject() != null) ParsedValue("", false) else null
                '[' -> if (skipArray()) ParsedValue("", false) else null
                't' -> if (s.startsWith("true", i)) { i += 4; ParsedValue("true", true) } else null
                'f' -> if (s.startsWith("false", i)) { i += 5; ParsedValue("false", true) } else null
                'n' -> if (s.startsWith("null", i)) { i += 4; ParsedValue("", false) } else null
                '-', in '0'..'9' -> parseNumber()?.let { ParsedValue(it, true) }
                else -> null
            }
        }

        private fun skipArray(): Boolean {
            if (s[i] != '[') return false
            i++
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++
                return true
            }
            while (true) {
                if (parseValue() == null) return false
                skipWs()
                if (i >= s.length) return false
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return true
                    }
                    else -> return false
                }
            }
        }

        private fun parseString(): String? {
            if (i >= s.length || s[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val ch = s[i++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) return null
                        when (val esc = s[i++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) return null
                                val code = s.substring(i, i + 4).toIntOrNull(16) ?: return null
                                i += 4
                                sb.append(code.toChar())
                            }
                            else -> return null
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) return null
                        sb.append(ch)
                    }
                }
            }
            return null
        }

        private fun parseNumber(): String? {
            val start = i
            if (i < s.length && s[i] == '-') i++
            if (i >= s.length || !s[i].isDigit()) return null
            while (i < s.length && s[i].isDigit()) i++
            if (i < s.length && s[i] == '.') {
                i++
                if (i >= s.length || !s[i].isDigit()) return null
                while (i < s.length && s[i].isDigit()) i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || !s[i].isDigit()) return null
                while (i < s.length && s[i].isDigit()) i++
            }
            return s.substring(start, i)
        }
    }
}
