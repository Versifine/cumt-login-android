package com.versi.cumtlogin

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.util.concurrent.Executors

/**
 * 下拉控制中心快捷磁贴：即使极端情况下后台被杀，点一下即可 1 秒完成登录并重新拉起监听服务。
 */
class CampusTileService : TileService() {
    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        if (LoginStore.isWatcherEnabled(this)) {
            SystemTriggerRegistrar.registerSystemCallbacks(this)
            SystemTriggerRegistrar.startWatcherService(this, CampusWatcherService.ACTION_START)
        }
        updateTile(Tile.STATE_ACTIVE, "正在登录…")
        executor.execute {
            val subtitle = try {
                val res = PortalClient.checkOnce(this, force = true)
                when (res.outcome) {
                    CheckOutcome.LOGGED_IN -> "已登录"
                    CheckOutcome.ONLINE -> "已在线"
                    CheckOutcome.NOT_ON_CAMPUS -> "未连 CUMT_Stu"
                    CheckOutcome.BUSY -> "检查中"
                    CheckOutcome.COOLDOWN -> "冷却中"
                }
            } catch (e: PortalException) {
                val msg = e.message ?: "登录失败"
                LoginStore.appendLog(this, msg)
                "失败"
            }
            val active = subtitle == "已登录" || subtitle == "已在线"
            updateTile(if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE, subtitle)
        }
    }

    private fun refreshTileState() {
        val wifi = CampusWifi.findActive(this)
        if (wifi != null) {
            updateTile(Tile.STATE_ACTIVE, wifi.ssid)
        } else {
            updateTile(Tile.STATE_INACTIVE, "未连 CUMT_Stu")
        }
    }

    private fun updateTile(state: Int, subtitle: String) {
        val tile = qsTile ?: return
        tile.state = state
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitle
        }
        tile.updateTile()
    }
}
