package com.versi.cumtlogin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 适配主流 Android 厂商的自启动 / 后台运行设置入口，无匹配时自动回退至系统应用详情页。
 */
object OemSettingsHelper {
    private val manufacturer: String
        get() = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()

    fun oemTip(): String = when {
        "honor" in manufacturer ->
            "荣耀 MagicOS：建议在「应用启动管理」关闭自动管理，开启允许自启动 / 关联启动 / 后台活动，并在最近任务加锁。"
        "huawei" in manufacturer ->
            "华为 HarmonyOS / EMUI：建议在「应用启动管理」设为手动管理（允许自启动、关联启动与后台活动）。"
        "xiaomi" in manufacturer || "redmi" in manufacturer || "poco" in manufacturer ->
            "小米 / Redmi HyperOS / MIUI：建议开启「自启动」，并在「省电策略」中设为「无限制」。"
        "oppo" in manufacturer || "oneplus" in manufacturer || "realme" in manufacturer ->
            "OPPO / 一加 / 真我 ColorOS：建议在「耗电管理」中开启「允许完全后台行为」与「允许应用自启动」。"
        "vivo" in manufacturer || "iqoo" in manufacturer ->
            "vivo / iQOO OriginOS：建议在「耗电管理」中设为「允许后台高耗电」，并在「权限管理」中允许自启动。"
        "samsung" in manufacturer ->
            "三星 One UI：建议在「电池」中设为「不受限制」，且不要将本应用加入休眠列表。"
        else ->
            "建议保持电池优化为「无限制」，并将下拉控制中心「CUMT 校园网」磁贴添加到快捷开关作为一键兜底。"
    }

    fun openAutostartSettings(context: Context) {
        val candidates = buildList {
            when {
                "honor" in manufacturer -> {
                    add(Intent("hihonor.intent.action.HSM_STARTUPAPP_MANAGER"))
                    add(component("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"))
                    add(component("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"))
                }
                "huawei" in manufacturer -> {
                    add(component("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"))
                    add(component("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"))
                    add(component("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"))
                }
                "xiaomi" in manufacturer || "redmi" in manufacturer || "poco" in manufacturer -> {
                    add(component("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
                    add(component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))
                }
                "oppo" in manufacturer || "oneplus" in manufacturer || "realme" in manufacturer -> {
                    add(component("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"))
                    add(component("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"))
                    add(component("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"))
                    add(component("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"))
                }
                "vivo" in manufacturer || "iqoo" in manufacturer -> {
                    add(component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"))
                    add(component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"))
                    add(component("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"))
                }
                "samsung" in manufacturer -> {
                    add(component("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"))
                    add(component("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"))
                }
                "meizu" in manufacturer -> {
                    add(Intent("com.meizu.safe.security.SHOW_APPSEC").putExtra("packageName", context.packageName))
                }
            }
            add(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        }

        for (intent in candidates) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
    }

    private fun component(pkg: String, cls: String): Intent =
        Intent().setComponent(ComponentName(pkg, cls))
}
