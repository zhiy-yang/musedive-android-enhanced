// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.keepalive

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import gg.neighbor.musedive.a11y.DisplayInfo
import gg.neighbor.musedive.a11y.GestureDriver
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.museDive
import kotlinx.coroutines.delay

/** Invisible transient activity that turns the screen on cleanly on Android 8.1+. */
class WakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dismiss = intent?.getBooleanExtra(EXTRA_DISMISS_KEYGUARD, false) == true
        if (dismiss) {
            val km = getSystemService(KeyguardManager::class.java)
            if (km != null && !km.isKeyguardSecure) {
                runCatching { km.requestDismissKeyguard(this, null) }
            }
        }
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 450L)
    }

    companion object {
        const val EXTRA_DISMISS_KEYGUARD = "dismiss_keyguard"
    }
}

object ScreenWaker {
    @Suppress("DEPRECATION")
    suspend fun wake(context: Context, keepOn: Boolean?, unlockSwipe: Boolean): Map<String, Any?> {
        val app = context.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        val km = app.getSystemService(KeyguardManager::class.java)
        val wasOn = power.isInteractive

        // 1. Short WakeLock with ACQUIRE_CAUSES_WAKEUP.
        val wl = runCatching {
            power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "MuseDive:RemoteWake",
            ).apply {
                setReferenceCounted(false)
                acquire(5_000L)
            }
        }.getOrNull()

        // 2. Launch invisible WakeActivity (preferring accessibility service context to bypass BG restrictions).
        val launcherCtx: Context = PilotAccessibilityService.current ?: app
        val intent = Intent(launcherCtx, WakeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(WakeActivity.EXTRA_DISMISS_KEYGUARD, unlockSwipe)
        runCatching { launcherCtx.startActivity(intent) }

        delay(450L)

        // 3. Optional non-secure swipe-up unlock.
        var swiped = false
        if (unlockSwipe && km.isKeyguardLocked && !km.isKeyguardSecure) {
            val svc = PilotAccessibilityService.current
            if (svc != null) {
                val display = DisplayInfo(app)
                val size = display.sizeDp()
                swiped = GestureDriver(svc, display).swipe(size.x / 2.0, size.y * 0.85, size.x / 2.0, size.y * 0.25, 300L)
                delay(350L)
            }
        }

        // 4. Optional persistent WakeLock toggle.
        val keeper = app.museDive.screenKeeper
        if (keepOn != null) keeper.set(keepOn, null)

        runCatching { if (wl?.isHeld == true) wl.release() }
        return linkedMapOf(
            "was_screen_on" to wasOn,
            "screen_on" to power.isInteractive,
            "keyguard_locked" to km.isKeyguardLocked,
            "keyguard_secure" to km.isKeyguardSecure,
            "unlock_swiped" to swiped,
            "wakelock_active" to keeper.active.value,
        )
    }
}
