<p align="center">
  <img src="assets/logo.png" alt="CUMT 自动登录 Logo" width="144" height="144" />
</p>

<h1 align="center">CUMT 自动登录（Android）</h1>

<p align="center">
  适用于中国矿业大学 <code>CUMT_Stu</code>（<code>http://10.2.5.251</code> Dr.COM Portal）的轻量原生 Android 自动登录工具<br/>
  <strong>零第三方 SDK · 全品牌 Android 通用 · 开 5G 流量也能稳登 · 毫秒级抢先认证 · 五层防杀保活</strong>
</p>

---

## 核心亮点

- **仅在 Wi-Fi 连接至 `CUMT_Stu` 时触发**
  严格校对已连接的 `802-11-wireless` Wi-Fi SSID（仅匹配 `CUMT_Stu` / `cumtstu` / `CUMT-Stu`，自动排除 `CUMT_Tec`、移动数据、VPN 与其他 Wi-Fi）；30 秒触发窗口内完成登录或超时即立即休眠，绝不后台持续轮询耗电。
- **开着 5G / 移动数据也能成功登录**
  - 监听请求显式移除 `NET_CAPABILITY_FOREGROUND` 与 `VALIDATED` 限制，兼容各家 ROM 的「智能切网 / WLAN+ / 双通道加速」。
  - 所有认证请求强制通过 `wifiNetwork.openConnection(url, Proxy.NO_PROXY)` 绑定至 Wi-Fi 网卡发出，绝不误走 5G 蜂窝流量或系统 HTTP 代理。
- **连上 Wi-Fi 瞬间完成登录，尽量不跳浏览器**
  - 监听 `onLinkPropertiesChanged`，在 DHCP 分配 `10.x.x.x` IPv4 的毫秒级瞬间立即触发。
  - 快速路径直接复用 `chkstatus` 返回的校园网 IP 与 MAC（约 150ms 内完成认证），登录后立即调用 `ConnectivityManager.reportNetworkConnectivity(wifiNetwork, true)` 通知系统立刻完成网络验证，抢先压掉 Captive Portal 跳浏览器并把默认路由切回 Wi-Fi。
- **六层全品牌 Android 防杀保活与防误划**
  1. **从最近任务隐藏开关（默认开启）**：通过 `AppTask.setExcludeFromRecents(true)` 让主界面在返回桌面后从多任务卡片隐身，彻底避免习惯性上滑清后台误划（若习惯用底部「一键清理」，也可关闭此开关后在多任务下拉加锁）。
  2. `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` 低打扰静音常驻监听服务（无 Android 15/16/17 后台时长限制，通知栏自带「立即登录」按钮）+ `onTaskRemoved()` 被划掉瞬间通过 `AlarmManager` + `JobScheduler` 双通道自救拉活。
  3. `system_server` 级 `PendingIntent` 回调（Wi-Fi 连接 + `CAPTIVE_PORTAL` 双注册）：即使进程被系统查杀，连接校园网时仍可由系统自动唤醒并完成登录。
  4. `JobScheduler` 持久化 Wi-Fi 守护任务（`setPersisted(true)`），支持重启与后台静默清理后的低功耗自动拉活。
  5. `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` 开机与更新自动恢复监听，加亮屏解锁（`ACTION_USER_PRESENT`，90 秒防抖）无感兜底重连。
  6. 下拉控制中心快捷磁贴（**CUMT 校园网**），任何时候点一下 1 秒手动触发并拉起服务。
- **安全与隐私**
  - 明文 HTTP 仅通过 `network_security_config.xml` 单独放行 `10.2.5.251`，并禁止重定向以防凭据外泄。
  - 账号密码仅保存在本机应用私有目录 `files/config.json`（权限 `600`），且日志严格脱敏不记录密码。

---

## 全品牌 Android 保活指南

本应用支持 **Android 8.0 ~ Android 17（API 26–37）**，内建主流厂商系统设置直达入口（点击应用内「打开系统自启动 / 后台管理」即可）：

| 手机品牌 / 系统 | 推荐设置 |
| :--- | :--- |
| **小米 / Redmi（HyperOS / MIUI）** | 应用信息 → 开启「自启动」；省电策略设为「无限制」；最近任务加锁 |
| **荣耀（MagicOS）** | 手机管家 → 应用启动管理 → 关闭自动管理，开启允许自启动 / 关联启动 / 后台活动；最近任务加锁 |
| **华为（HarmonyOS / EMUI）** | 应用启动管理 → 设为手动管理（允许自启动 / 关联启动 / 后台活动） |
| **OPPO / 一加 / 真我（ColorOS）** | 应用耗电管理 → 开启「允许完全后台行为」与「允许应用自启动」 |
| **vivo / iQOO（OriginOS）** | 耗电管理 → 设为「允许后台高耗电」；权限管理中允许自启动 |
| **三星（One UI）** | 应用信息 → 电池设为「不受限制」，不加入休眠列表 |
| **原生 Android / Pixel 等** | 允许忽略电池优化即可 |

> **通用必做两项**：
> 1. 位置权限选择 **「始终允许」**（Android 10+ 后台读取 Wi-Fi SSID `CUMT_Stu` 的系统硬性要求）。
> 2. 若手机开启 Clash / Mihomo / v2rayNG 等代理软件，请将本应用（`com.versi.cumtlogin`）加入分应用代理绕过列表，或确保 `10.0.0.0/8` 直连。

---

## 构建与安装

需要 **JDK 17+** 与 **Android SDK（compileSdk 37.2 / targetSdk 36）**：

```bash
# 运行单元测试并构建 APK
./gradlew testDebugUnitTest assembleDebug

# 通过 USB (ADB) 安装到手机
adb install -r --user 0 app/build/outputs/apk/debug/app-debug.apk
```

可选通过 ADB 一步授齐权限与 Doze 白名单（适合开发者 / 调试安装）：

```bash
adb shell pm grant --user 0 com.versi.cumtlogin android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant --user 0 com.versi.cumtlogin android.permission.ACCESS_FINE_LOCATION
adb shell pm grant --user 0 com.versi.cumtlogin android.permission.ACCESS_BACKGROUND_LOCATION
adb shell pm grant --user 0 com.versi.cumtlogin android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +com.versi.cumtlogin
```

### 可选：彻底禁止系统 Captive Portal 跳浏览器

默认情况下应用会在 IPv4 就绪后约 150ms 内完成认证，抢在系统弹窗之前。若在弱信号 AP 仍偶尔触发系统认证页，可通过 ADB 关闭系统 Captive Portal 自动提示（注意：外出连接酒店/咖啡厅等需网页登录的公共 Wi-Fi 时需手动打开浏览器）：

```bash
adb shell settings put global captive_portal_mode 0
# 恢复默认：
adb shell settings delete global captive_portal_mode
```

---

## 协议与致谢

本项目基于 [MIT License](LICENSE) 开源，仅用于中国矿业大学校园网个人设备便捷认证。
