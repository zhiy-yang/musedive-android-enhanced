// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.keepalive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.ui.SettingsLinks

/** Boot auto-start, package-replace revive, and Honor/Huawei battery keep-alive helpers. */
object KeepAlive {
    private const val REVIVE_REQ = 4091

    fun ensureLinkRunning(context: Context): Boolean {
        val app = context.museDive
        if (!app.prefs.agreed.value || !app.prefs.shouldRun) return false
        if (MuseLinkService.running.value) return true
        if (MuseLinkService.start(context, withMicrophone = false)) return true
        PilotAccessibilityService.current?.let { return it.ensureLinkRunning() }
        scheduleRevive(context, 15_000L)
        return false
    }

    fun scheduleRevive(context: Context, delayMs: Long) {
        val app = context.museDive
        if (!app.prefs.agreed.value || !app.prefs.shouldRun) return
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, InternalReviveReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            context, REVIVE_REQ, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            am.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1_000L),
                pi,
            )
        }
    }

    fun cancelRevive(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(context, InternalReviveReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            context, REVIVE_REQ, intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        runCatching { am.cancel(pi) }
    }

    /** Opens Honor/Huawei Auto-launch & Protected Apps settings when present, else App Info. */
    fun openHonorKeepAlive(context: Context) {
        val candidates = listOf(
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.optimize.process.ProtectActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.mainscreen.MainScreenActivity"),
        )
        for (cn in candidates) {
            val intent = Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
        SettingsLinks.open(context, SettingsLinks.appInfo(context))
    }
}

class BootAndReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            KeepAlive.ensureLinkRunning(context.applicationContext)
        }
    }
}

class InternalReviveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        KeepAlive.ensureLinkRunning(context.applicationContext)
    }
}
