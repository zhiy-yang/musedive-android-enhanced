// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.status

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.core.command.DeviceTelemetry
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.notify.MuseNotificationListener

/** Collects live phone status for `device.health` and periodic heartbeat uploads. */
class DeviceTelemetryProvider(private val context: Context) {
    private val app = context.applicationContext

    fun snapshot(
        linkConnectedSinceElapsedMs: Long,
        reconnectCount: Int,
        activeLockOwner: String?,
    ): DeviceTelemetry {
        val batteryIntent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL || plugged > 0
        val source = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            else -> "none"
        }
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempC = tempTenths / 10.0

        val power = app.getSystemService(PowerManager::class.java)
        val km = app.getSystemService(KeyguardManager::class.java)
        val cm = app.getSystemService(ConnectivityManager::class.java)

        val (vpnActive, netType) = readNetwork(cm)
        val fgPkg = PilotAccessibilityService.current?.rootInActiveWindow?.packageName?.toString()
        val fgLabel = fgPkg?.let { resolveLabel(it) }
        val keeper = app.museDive.screenKeeper
        val uptime = if (linkConnectedSinceElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - linkConnectedSinceElapsedMs).coerceAtLeast(0L)
        } else 0L

        return DeviceTelemetry(
            batteryPercent = pct,
            charging = charging,
            chargeSource = source,
            batteryTempC = tempC,
            foregroundPackage = fgPkg,
            foregroundApp = fgLabel,
            screenOn = power.isInteractive,
            keyguardLocked = km.isKeyguardLocked,
            keyguardSecure = km.isKeyguardSecure,
            wakelockActive = keeper.active.value,
            wakelockMode = keeper.mode.value,
            vpnActive = vpnActive,
            networkType = netType,
            notificationListenerEnabled = MuseNotificationListener.isEnabled(app),
            batteryOptimizationIgnored = power.isIgnoringBatteryOptimizations(app.packageName),
            linkUptimeMs = uptime,
            reconnectCount = reconnectCount,
            unreadNotificationsCount = app.museDive.notifications.unreadCount(),
            activeLockOwner = activeLockOwner,
            timestampMs = System.currentTimeMillis(),
        )
    }

    @Suppress("DEPRECATION")
    private fun readNetwork(cm: ConnectivityManager?): Pair<Boolean, String> {
        if (cm == null) return false to "none"
        var vpn = false
        var type = "none"
        val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (activeCaps != null) {
            type = when {
                activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                else -> "other"
            }
            if (activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpn = true
        }
        if (!vpn) {
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    vpn = true
                    break
                }
            }
        }
        return vpn to type
    }

    private fun resolveLabel(pkg: String): String = runCatching {
        val pm = app.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
