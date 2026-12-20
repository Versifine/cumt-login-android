package com.versi.cumtlogin

import android.Manifest
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var tvWifiState: TextView
    private lateinit var tvWatcherState: TextView
    private lateinit var tvLastStatus: TextView
    private lateinit var switchWatcher: Switch
    private lateinit var switchExcludeRecents: Switch
    private lateinit var tvKeepAliveStatus: TextView
    private lateinit var etUsername: EditText
    private lateinit var etPassword: EditText
    private lateinit var spOperator: Spinner
    private lateinit var tvLogs: TextView

    private val operators = PortalProtocol.OPERATORS.keys.toList()
    private var suppressSwitchCallback = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshUi()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildContentView())
        applyExcludeFromRecents(LoginStore.isExcludeFromRecents(this))
        loadConfigIntoForm()
        if (LoginStore.isWatcherEnabled(this)) {
            SystemTriggerRegistrar.registerSystemCallbacks(this)
            SystemTriggerRegistrar.startWatcherService(this, CampusWatcherService.ACTION_START)
        }
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        applyExcludeFromRecents(LoginStore.isExcludeFromRecents(this))
        val filter = IntentFilter(LoginStore.ACTION_STATE_UPDATED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stateReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(stateReceiver, filter)
        }
        refreshUi()
    }

    override fun onPause() {
        try {
            unregisterReceiver(stateReceiver)
        } catch (_: Exception) {
        }
        super.onPause()
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildContentView(): View {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            fitsSystemWindows = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(28))
        }

        val title = TextView(this).apply {
            text = "CUMT_Stu 校园网自动登录"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
        }
        val subtitle = TextView(this).apply {
            text = "仅在 Wi-Fi 连接至 CUMT_Stu 时于 30 秒内自动触发 · 绑定 Wi-Fi 网卡直连 10.2.5.251"
            textSize = 13f
            setPadding(0, dp(4), 0, dp(14))
        }
        root.addView(title)
        root.addView(subtitle)

        // 1. 状态与操作卡片
        val statusCard = makeCard("当前状态")
        tvWifiState = TextView(this).apply { textSize = 14f }
        tvWatcherState = TextView(this).apply {
            textSize = 14f
            setPadding(0, dp(4), 0, 0)
        }
        tvLastStatus = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(4), 0, dp(10))
        }
        statusCard.addView(tvWifiState)
        statusCard.addView(tvWatcherState)
        statusCard.addView(tvLastStatus)

        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(10))
        }
        val switchLabel = TextView(this).apply {
            text = "启用自动监听（连上 CUMT_Stu 30 秒内触发）"
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        switchWatcher = Switch(this).apply {
            setOnCheckedChangeListener { _, isChecked ->
                if (suppressSwitchCallback) return@setOnCheckedChangeListener
                LoginStore.setWatcherEnabled(this@MainActivity, isChecked)
                if (isChecked) {
                    SystemTriggerRegistrar.registerSystemCallbacks(this@MainActivity)
                    SystemTriggerRegistrar.startWatcherService(this@MainActivity, CampusWatcherService.ACTION_START)
                    LoginStore.appendLog(this@MainActivity, "已开启自动登录监听。")
                } else {
                    SystemTriggerRegistrar.stopWatcherService(this@MainActivity)
                    LoginStore.appendLog(this@MainActivity, "已关闭自动登录监听。")
                }
                refreshUi()
            }
        }
        switchRow.addView(switchLabel)
        switchRow.addView(switchWatcher)
        statusCard.addView(switchRow)

        val recentsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(10))
        }
        val recentsLabel = TextView(this).apply {
            text = "从最近任务隐藏（防上滑误清后台）"
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        switchExcludeRecents = Switch(this).apply {
            setOnCheckedChangeListener { _, isChecked ->
                if (suppressSwitchCallback) return@setOnCheckedChangeListener
                LoginStore.setExcludeFromRecents(this@MainActivity, isChecked)
                applyExcludeFromRecents(isChecked)
                Toast.makeText(
                    this@MainActivity,
                    if (isChecked) "已从最近任务隐藏（返回桌面后隐身防误划）" else "已恢复在最近任务显示（可在多任务下拉加锁）",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        recentsRow.addView(recentsLabel)
        recentsRow.addView(switchExcludeRecents)
        statusCard.addView(recentsRow)

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCheck = Button(this).apply {
            text = "立即检查 / 登录"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { runImmediateCheck(force = false) }
        }
        val btnForce = Button(this).apply {
            text = "强制重试"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { runImmediateCheck(force = true) }
        }
        btnRow.addView(btnCheck)
        btnRow.addView(btnForce)
        statusCard.addView(btnRow)
        root.addView(statusCard)

        // 2. 系统保活检查卡片（适配主流 Android 品牌）
        val keepCard = makeCard("后台保活检查")
        tvKeepAliveStatus = TextView(this).apply {
            textSize = 13f
            setPadding(0, 0, 0, dp(8))
        }
        keepCard.addView(tvKeepAliveStatus)

        val keepBtns1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnPerms = Button(this).apply {
            text = "授予定位/通知权限"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { requestNeededPermissions() }
        }
        val btnBattery = Button(this).apply {
            text = "忽略电池优化"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { openBatteryOptimization() }
        }
        keepBtns1.addView(btnPerms)
        keepBtns1.addView(btnBattery)
        keepCard.addView(keepBtns1)

        val btnAutostart = Button(this).apply {
            text = "打开系统自启动 / 后台管理"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
            setOnClickListener { OemSettingsHelper.openAutostartSettings(this@MainActivity) }
        }
        keepCard.addView(btnAutostart)
        root.addView(keepCard)

        // 3. 账号设置卡片
        val accountCard = makeCard("校园网账号（本机加密目录保存）")
        etUsername = EditText(this).apply {
            hint = "学号（或带 @telecom/@cmcc/@unicom 的完整账号）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        etPassword = EditText(this).apply {
            hint = "校园网密码（已保存时留空表示不修改）"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        spOperator = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, operators)
        }
        val btnSave = Button(this).apply {
            text = "保存账号并启用监听"
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            setOnClickListener { saveAccountConfig() }
        }
        accountCard.addView(etUsername)
        accountCard.addView(etPassword)
        accountCard.addView(spOperator)
        accountCard.addView(btnSave)
        root.addView(accountCard)

        // 4. 运行日志卡片
        val logCard = makeCard("最近事件日志")
        tvLogs = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
        }
        logCard.addView(tvLogs)
        root.addView(logCard)

        scroll.addView(root)
        return scroll
    }

    private fun makeCard(titleText: String): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(18, 128, 128, 128))
                setStroke(dp(1), Color.argb(40, 128, 128, 128))
            }
        }
        val header = TextView(this).apply {
            text = titleText
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        }
        card.addView(header)
        return card
    }

    private fun loadConfigIntoForm() {
        val existing = LoginStore.readConfigOrNull(this) ?: return
        etUsername.setText(existing.username)
        etPassword.hint = "已保存密码（留空保持不变，填写则更新）"
        val idx = operators.indexOf(existing.operator)
        if (idx >= 0) spOperator.setSelection(idx)
    }

    private fun saveAccountConfig() {
        val existing = LoginStore.readConfigOrNull(this)
        val username = etUsername.text.toString().trim()
        val inputPassword = etPassword.text.toString()
        val password = inputPassword.ifEmpty { existing?.password.orEmpty() }
        val operator = operators.getOrElse(spOperator.selectedItemPosition) { operators.first() }
        try {
            val config = PortalProtocol.validateConfig(username, password, operator)
            LoginStore.writeConfig(this, config)
            LoginStore.setWatcherEnabled(this, true)
            SystemTriggerRegistrar.registerSystemCallbacks(this)
            SystemTriggerRegistrar.startWatcherService(this, CampusWatcherService.ACTION_START)
            etPassword.text.clear()
            etPassword.hint = "已保存密码（留空保持不变，填写则更新）"
            LoginStore.appendLog(this, "已更新校园网账号配置（${config.operator}）。")
            Toast.makeText(this, "已保存并启用监听", Toast.LENGTH_SHORT).show()
            runImmediateCheck(force = true)
        } catch (e: PortalException) {
            Toast.makeText(this, e.message ?: "配置无效", Toast.LENGTH_LONG).show()
        }
    }

    private fun runImmediateCheck(force: Boolean) {
        executor.execute {
            val msg = try {
                val res = PortalClient.checkOnce(this, force = force)
                if (res.outcome != CheckOutcome.LOGGED_IN) {
                    LoginStore.appendLog(this, res.message)
                }
                res.message
            } catch (e: PortalException) {
                val err = e.message ?: "登录检查失败"
                LoginStore.setLastStatus(this, err)
                LoginStore.appendLog(this, err)
                err
            }
            runOnUiThread {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                refreshUi()
            }
        }
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        } else {
            Toast.makeText(this, "所需权限均已授予", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openBatteryOptimization() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun applyExcludeFromRecents(exclude: Boolean) {
        val am = getSystemService(ActivityManager::class.java) ?: return
        am.appTasks.forEach { task ->
            try {
                task.setExcludeFromRecents(exclude)
            } catch (_: Exception) {
            }
        }
    }

    private fun refreshUi() {
        val wifi = CampusWifi.findActive(this)
        tvWifiState.text = if (wifi != null) {
            "Wi-Fi：已连接 ${wifi.ssid}（IP: ${wifi.ipv4 ?: "获取中"}）"
        } else {
            "Wi-Fi：当前未连接 CUMT_Stu"
        }

        val enabled = LoginStore.isWatcherEnabled(this)
        val running = CampusWatcherService.isRunning
        tvWatcherState.text = "监听服务：${if (running) "运行中（前台保活）" else if (enabled) "系统唤醒待机" else "已关闭"}"
        tvLastStatus.text = "最近状态：${LoginStore.getLastStatus(this)}"

        suppressSwitchCallback = true
        switchWatcher.isChecked = enabled
        switchExcludeRecents.isChecked = LoginStore.isExcludeFromRecents(this)
        suppressSwitchCallback = false

        val fineLoc = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val bgLoc = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val notif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val pm = getSystemService(PowerManager::class.java)
        val batteryOk = pm?.isIgnoringBatteryOptimizations(packageName) == true
        val configOk = LoginStore.hasConfig(this)

        tvKeepAliveStatus.text = buildString {
            appendLine("${mark(configOk)} 校园网账号配置（${if (configOk) "已配置" else "未配置"}）")
            appendLine("${mark(fineLoc && bgLoc)} 位置权限（始终允许：用于后台识别 CUMT_Stu）")
            appendLine("${mark(notif)} 通知权限（静音常驻前台保活）")
            appendLine("${mark(batteryOk)} 系统电池优化白名单（免 Doze 休眠限制）")
            append("• ${OemSettingsHelper.oemTip()}")
        }

        val logs = LoginStore.getLogs(this)
        tvLogs.text = logs.ifBlank { "暂无记录" }
    }

    private fun mark(ok: Boolean): String = if (ok) "✓" else "!"
}
