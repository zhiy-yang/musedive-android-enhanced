// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.talk.TalkActivity
import gg.neighbor.musedive.talk.TalkTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * MuseDive's hands and eyes on Android. It watches for payment windows, times the settle wait,
 * answers the accessibility button, keeps a 1x1 FLAG_KEEP_SCREEN_ON overlay when WakeLock is on,
 * and runs a lightweight watchdog to revive [MuseLinkService] if killed.
 */
class PilotAccessibilityService : AccessibilityService() {
    val cursor = MuseCursor(this)
    private var companionFace: MuseCompanion? = null
    private var serviceScope: CoroutineScope? = null
    private var keepOnView: View? = null
    @Volatile var lastEventMs: Long = 0
        private set

    private val buttonCallback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            TalkTrigger.press(this@PilotAccessibilityService)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        PaymentStop.dismiss(this)
        current = this
        companionFace?.stop()
        companionFace = MuseCompanion(this).also { it.start() }
        lastEventMs = SystemClock.uptimeMillis()
        accessibilityButtonController.registerAccessibilityButtonCallback(buttonCallback)
        ensureLinkRunning()
        startKeepAliveAndOverlay()
    }

    fun ensureLinkRunning(): Boolean {
        val prefs = museDive.prefs
        if (!prefs.agreed.value || !prefs.shouldRun || MuseLinkService.running.value) return MuseLinkService.running.value
        if (MuseLinkService.start(this, withMicrophone = false)) return true
        // Android refused the background start: an accessibility service may open an activity, and the
        // invisible TalkActivity starts the link from the foreground.
        return runCatching {
            startActivity(TalkTrigger.intent(this).putExtra(TalkActivity.EXTRA_START_ONLY, true))
        }.isSuccess
    }

    private fun startKeepAliveAndOverlay() {
        serviceScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        serviceScope = scope
        // Sync 1x1 transparent FLAG_KEEP_SCREEN_ON overlay with ScreenKeeper (reliable on Honor MagicOS).
        scope.launch {
            museDive.screenKeeper.active.collect { active ->
                if (active) attachKeepOnOverlay() else detachKeepOnOverlay()
            }
        }
        // Lightweight watchdog to keep MuseLinkService alive if killed by the OS.
        scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(WATCHDOG_MS)
                ensureLinkRunning()
            }
        }
    }

    private fun attachKeepOnOverlay() {
        if (keepOnView != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        val view = View(this)
        val params = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 0f
        }
        if (runCatching { wm.addView(view, params) }.isSuccess) {
            keepOnView = view
        }
    }

    private fun detachKeepOnOverlay() {
        val view = keepOnView ?: return
        keepOnView = null
        runCatching { getSystemService(WindowManager::class.java)?.removeViewImmediate(view) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastEventMs = SystemClock.uptimeMillis()
        if (current !== this || event == null || !PaymentStop.matches(event.eventType, event.packageName)) return
        // Preserve shouldRun so the owner can restart the link by re-enabling accessibility.
        disableSelf()
        clear()
        stopService(Intent(this, MuseLinkService::class.java))
        runCatching { PaymentStop.remind(this) }
    }

    override fun onInterrupt() = cursor.clear()

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun clear() {
        serviceScope?.cancel()
        serviceScope = null
        detachKeepOnOverlay()
        companionFace?.stop()
        companionFace = null
        cursor.clear()
        runCatching { accessibilityButtonController.unregisterAccessibilityButtonCallback(buttonCallback) }
        if (current === this) current = null
    }

    companion object {
        private const val WATCHDOG_MS = 30_000L

        /** The connected service, or null while the owner has it turned off. */
        @Volatile var current: PilotAccessibilityService? = null
            private set
    }
}
