// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import gg.neighbor.musedive.core.command.CapturedNotification
import gg.neighbor.musedive.core.command.ClearInputResult
import gg.neighbor.musedive.core.command.ClipboardResult
import gg.neighbor.musedive.core.command.Clock
import gg.neighbor.musedive.core.command.CropRect
import gg.neighbor.musedive.core.command.DeviceTelemetry
import gg.neighbor.musedive.core.command.GalleryItem
import gg.neighbor.musedive.core.command.GlobalAction
import gg.neighbor.musedive.core.command.InputFieldState
import gg.neighbor.musedive.core.command.KeyAction
import gg.neighbor.musedive.core.command.LauncherApp
import gg.neighbor.musedive.core.command.OcrResult
import gg.neighbor.musedive.core.command.OpenPageRequest
import gg.neighbor.musedive.core.command.OpenPageResult
import gg.neighbor.musedive.core.command.PhoneActions
import gg.neighbor.musedive.core.command.Point
import gg.neighbor.musedive.core.command.Readiness
import gg.neighbor.musedive.core.command.SavedMediaResult
import gg.neighbor.musedive.core.command.ScreenItem
import gg.neighbor.musedive.core.command.ScreenSnapshot
import gg.neighbor.musedive.core.command.Screenshot
import gg.neighbor.musedive.core.command.ScreenshotOptions
import gg.neighbor.musedive.core.command.ScrollPick
import gg.neighbor.musedive.core.command.TapKind
import gg.neighbor.musedive.core.command.TextField
import gg.neighbor.musedive.keepalive.ScreenWaker
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.notify.MuseNotificationListener
import gg.neighbor.musedive.ocr.OcrEngine
import gg.neighbor.musedive.util.ClipboardHelper
import gg.neighbor.musedive.util.MediaTransfer
import gg.neighbor.musedive.util.PageOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object AndroidClock : Clock {
    override fun nowMs() = SystemClock.uptimeMillis()
    override suspend fun sleep(ms: Long) = delay(ms)
}

/**
 * core's [PhoneActions] over the accessibility service. Every call finds the service afresh: the owner may turn it
 * off at any time, and then calls answer "not possible" instead of failing.
 */
class AccessibilityPhone(
    context: Context,
    private val telemetrySource: (() -> DeviceTelemetry)? = null,
) : PhoneActions {
    private val app = context.applicationContext
    private val display = DisplayInfo(app)
    private val launcher = AppLauncher(app)
    private var screenshotter: Pair<AccessibilityService, Screenshotter>? = null

    private val service: PilotAccessibilityService? get() = PilotAccessibilityService.current

    override fun readiness() = Readiness(
        accessibility = service != null,
        sdkInt = Build.VERSION.SDK_INT,
        screenshotSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
        imeAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
    )

    override fun lastEventMs() = service?.lastEventMs ?: 0L
    override fun displaySizeDp(): Point = display.sizeDp()
    override fun activePackage(): String? = service?.rootInActiveWindow?.packageName?.toString()

    override fun visiblePackages(): Set<String> {
        val s = service ?: return emptySet()
        val windows = runCatching { s.windows }.getOrDefault(emptyList())
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .mapNotNull { it.root?.packageName?.toString() }
        return windows.toSet() + setOfNotNull(activePackage())
    }

    override suspend fun snapshot(): ScreenSnapshot? = withContext(Dispatchers.Default) {
        service?.let { runCatching { ScreenTreeReader(it, display).read() }.getOrNull() }
    }

    override suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String? {
        val s = service ?: return null
        return GestureDriver(s, display).tap(x, y, kind, target?.ref as? AccessibilityNodeInfo)
    }

    override suspend fun swipe(fromX: Double, fromY: Double, toX: Double, toY: Double, durationMs: Long): Boolean {
        val s = service ?: return false
        return GestureDriver(s, display).swipe(fromX, fromY, toX, toY, durationMs)
    }

    override suspend fun global(action: GlobalAction): Boolean = service?.performGlobalAction(GlobalKeys.id(action) ?: return false) == true

    override suspend fun scroll(forward: Boolean): Boolean = withContext(Dispatchers.Default) {
        val s = service ?: return@withContext false
        val node = verticalScrollable(s) ?: return@withContext false
        val direct = if (forward) AccessibilityAction.ACTION_SCROLL_DOWN else AccessibilityAction.ACTION_SCROLL_UP
        if (node.actionList.any { it.id == direct.id }) return@withContext node.performAction(direct.id)
        node.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    override suspend fun launcherApps(): List<LauncherApp> = withContext(Dispatchers.Default) { launcher.apps() }
    override suspend fun launch(app: LauncherApp): Boolean = AppLauncher(service ?: return false).launch(app)
    override fun homePackages(): Set<String> = launcher.homePackages()

    override suspend fun screenshot(maxSide: Int, quality: Double): Screenshot =
        screenshot(ScreenshotOptions(maxSide = maxSide, quality = quality))

    override suspend fun screenshot(options: ScreenshotOptions): Screenshot {
        val s = service ?: return Screenshot.Unavailable("accessibility_off")
        val shooter = shooterFor(s)
        return shooter.capture(options, display.density())
    }

    private fun shooterFor(s: AccessibilityService): Screenshotter =
        screenshotter?.takeIf { it.first === s }?.second ?: Screenshotter(s).also { screenshotter = s to it }

    override suspend fun focusedField(): TextField? = service?.let { TextEntry(it).focused() }
    override suspend fun reread(field: TextField): TextField? = service?.let { TextEntry(it).reread(field) }
    override suspend fun setText(field: TextField, value: String, caret: Int) = service?.let { TextEntry(it).setText(field, value, caret) } == true
    override suspend fun paste(field: TextField, text: String, replaceAll: Boolean) = service?.let { TextEntry(it).paste(field, text, replaceAll) } == true
    override suspend fun imeCommit(field: TextField, text: String, replaceAll: Boolean) =
        service?.let { TextEntry(it).imeCommit(field, text, replaceAll) } == true
    override suspend fun imeCommitBlind(text: String) =
        service?.let { TextEntry(it).imeCommitBlind(text) } == true

    override suspend fun imeClearBlind(): ClearInputResult? = service?.let { TextEntry(it).imeClearBlind() }

    override suspend fun imeInputState(): InputFieldState? {
        val s = service ?: return null
        val kb = runCatching {
            s.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(false)
        return TextEntry(s).imeInputState(activePackage(), kb)
    }

    override suspend fun ocrScreen(crop: CropRect?): OcrResult? {
        val s = service ?: return null
        val full = shooterFor(s).captureBitmap() ?: return null
        val density = display.density()
        val d = density.toDouble().coerceAtLeast(0.5)
        val fullW = full.width / d
        val fullH = full.height / d
        var cropped: Bitmap = full
        var offX = 0.0
        var offY = 0.0
        return try {
            if (crop != null) {
                val left = (crop.x * d).toInt().coerceIn(0, full.width - 1)
                val top = (crop.y * d).toInt().coerceIn(0, full.height - 1)
                val right = ((crop.x + crop.w) * d).toInt().coerceIn(left + 1, full.width)
                val bottom = ((crop.y + crop.h) * d).toInt().coerceIn(top + 1, full.height)
                cropped = Bitmap.createBitmap(full, left, top, right - left, bottom - top)
                offX = left / d
                offY = top / d
            }
            runCatching { OcrEngine.recognize(cropped, density, offX, offY, fullW, fullH) }.getOrNull()
        } finally {
            if (cropped !== full) cropped.recycle()
            full.recycle()
        }
    }

    override fun deviceTelemetry(): DeviceTelemetry? = telemetrySource?.invoke()

    override suspend fun setWakeLock(enabled: Boolean?, mode: String?): Pair<Boolean, String> =
        app.museDive.screenKeeper.set(enabled, mode)

    override suspend fun wakeScreen(keepOn: Boolean?, unlockSwipe: Boolean): Map<String, Any?> =
        ScreenWaker.wake(app, keepOn, unlockSwipe)

    override suspend fun clipboardRead(): ClipboardResult = ClipboardHelper.read(app)

    override suspend fun clipboardWrite(text: String, sensitive: Boolean): Boolean =
        ClipboardHelper.write(app, text, sensitive)

    override suspend fun openPage(req: OpenPageRequest): OpenPageResult = PageOpener.open(app, req)

    override suspend fun saveMedia(bytes: ByteArray, filename: String, mimeType: String, album: String?): SavedMediaResult =
        MediaTransfer.saveToGallery(app, bytes, filename, mimeType, album)

    override suspend fun downloadUrl(url: String): Pair<ByteArray, String>? = MediaTransfer.downloadUrl(url)

    override suspend fun listGallery(limit: Int): List<GalleryItem> = MediaTransfer.listGallery(app, limit)

    override suspend fun readGalleryFile(id: String): Triple<ByteArray, String, String>? =
        MediaTransfer.readGalleryItem(app, id)

    override fun activeStatusBarNotifications(): List<CapturedNotification> {
        val listener = MuseNotificationListener.current ?: return emptyList()
        return listener.activeWatched(app.museDive.prefs.notifyWatchPackages.value)
    }

    override fun configureNotifications(pushEnabled: Boolean?, watchPackages: Set<String>?, sessionId: String?): Map<String, Any?> {
        val prefs = app.museDive.prefs
        pushEnabled?.let { prefs.setNotifyPushEnabled(it) }
        watchPackages?.let { prefs.setNotifyWatchPackages(it) }
        sessionId?.let { prefs.notifyChatSessionId = it }
        return linkedMapOf(
            "listener_enabled" to MuseNotificationListener.isEnabled(app),
            "push_enabled" to prefs.notifyPushEnabled.value,
            "watch_packages" to prefs.notifyWatchPackages.value.toList(),
            "session_id" to prefs.notifyChatSessionId.orEmpty(),
        )
    }

    override suspend fun enter(field: TextField): String? = service?.let { TextEntry(it).enter(field) }

    override suspend fun key(action: KeyAction, field: TextField?): String? {
        val s = service ?: return null
        return GlobalKeys.press(s, TextEntry(s), action, field)
    }

    private fun verticalScrollable(s: AccessibilityService): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val candidates = mutableListOf<ScrollPick.Candidate>()
        fun walk(node: AccessibilityNodeInfo, budget: IntArray) {
            if (budget[0]-- <= 0) return
            if (node.isScrollable && node.isVisibleToUser) {
                val r = Rect().also(node::getBoundsInScreen)
                nodes += node
                candidates += ScrollPick.Candidate(r.width() * r.height(), sideways(node), upDown(node))
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, budget) }
        }
        s.rootInActiveWindow?.let { walk(it, intArrayOf(4_000)) }
        return ScrollPick.vertical(candidates)?.let(nodes::get)
    }

    private fun upDown(node: AccessibilityNodeInfo): Boolean {
        val ids = node.actionList.map { it.id }
        val paging = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(AccessibilityAction.ACTION_PAGE_UP.id, AccessibilityAction.ACTION_PAGE_DOWN.id)
        } else {
            emptyList()
        }
        return (listOf(AccessibilityAction.ACTION_SCROLL_UP.id, AccessibilityAction.ACTION_SCROLL_DOWN.id) + paging).any { it in ids }
    }

    private fun sideways(node: AccessibilityNodeInfo): Boolean {
        val ids = node.actionList.map { it.id }
        val paging = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(AccessibilityAction.ACTION_PAGE_LEFT.id, AccessibilityAction.ACTION_PAGE_RIGHT.id)
        } else {
            emptyList()
        }
        val oneRow = node.collectionInfo?.let { it.rowCount == 1 && it.columnCount > 1 } == true
        return oneRow || (listOf(AccessibilityAction.ACTION_SCROLL_LEFT.id, AccessibilityAction.ACTION_SCROLL_RIGHT.id) + paging).any { it in ids }
    }
}
