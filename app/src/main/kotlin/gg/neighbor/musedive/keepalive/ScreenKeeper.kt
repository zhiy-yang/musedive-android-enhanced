// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.keepalive

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import gg.neighbor.musedive.museDive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Keeps the screen awake without tapping using both a PowerManager WakeLock and a 1x1 transparent
 * FLAG_KEEP_SCREEN_ON accessibility overlay (reliable on Honor MagicOS).
 */
class ScreenKeeper(context: Context) {
    private val app = context.applicationContext
    private val power = app.getSystemService(PowerManager::class.java)
    private val lock = Any()
    private var wakeLock: PowerManager.WakeLock? = null

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _mode = MutableStateFlow("dim")
    val mode: StateFlow<String> = _mode.asStateFlow()

    /** Restores persisted preference on service start. */
    fun syncFromPrefs() {
        val prefs = app.museDive.prefs
        apply(prefs.keepScreenOn.value, prefs.keepScreenMode)
    }

    fun set(enabled: Boolean?, requestedMode: String?): Pair<Boolean, String> {
        val prefs = app.museDive.prefs
        val targetMode = requestedMode?.lowercase()?.takeIf { it == "bright" || it == "dim" } ?: prefs.keepScreenMode
        val targetEnabled = enabled ?: prefs.keepScreenOn.value
        prefs.setKeepScreenOn(targetEnabled, targetMode)
        apply(targetEnabled, targetMode)
        return _active.value to _mode.value
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun apply(enabled: Boolean, targetMode: String) {
        synchronized(lock) {
            _mode.value = targetMode
            if (!enabled) {
                releaseLocked()
                _active.value = false
                return
            }
            val level = if (targetMode == "bright") PowerManager.SCREEN_BRIGHT_WAKE_LOCK else PowerManager.SCREEN_DIM_WAKE_LOCK
            val flags = level or PowerManager.ON_AFTER_RELEASE or PowerManager.ACQUIRE_CAUSES_WAKEUP
            releaseLocked()
            runCatching {
                val wl = power.newWakeLock(flags, "MuseDive:KeepScreenOn").apply {
                    setReferenceCounted(false)
                    acquire()
                }
                wakeLock = wl
            }
            _active.value = true
        }
    }

    fun releaseAll() = synchronized(lock) {
        releaseLocked()
        _active.value = false
    }

    private fun releaseLocked() {
        wakeLock?.let { wl ->
            runCatching { if (wl.isHeld) wl.release() }
        }
        wakeLock = null
    }
}
