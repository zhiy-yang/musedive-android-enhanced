// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

/** Time for commands; tests use a virtual one. Milliseconds on a monotonic clock. */
interface Clock {
    fun nowMs(): Long
    suspend fun sleep(ms: Long)
}

/** What the phone can do right now, for `device.health` and the not-ready guard. */
data class Readiness(
    val accessibility: Boolean,
    val sdkInt: Int,
    val screenshotSupported: Boolean,
    val imeAccess: Boolean,
)

enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, POWER_DIALOG, LOCK_SCREEN, TAKE_SCREENSHOT }

sealed class TapKind {
    data object Single : TapKind()
    data object Double : TapKind()
    data class Long(val ms: Int) : TapKind()
}

/** An installed app as its launcher icon shows it. */
data class LauncherApp(val label: String, val packageName: String)

sealed class Screenshot {
    class Jpeg(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val format: String = "jpeg",
        val diffCropped: Boolean = false,
        val cropDp: CropRect? = null,
        val diffRatio: Double? = null,
    ) : Screenshot()
    data class Unchanged(val diffRatio: Double = 0.0) : Screenshot()
    /** [reason]: `api_level`, `secure_window`, `rate_limited`, `failed`. */
    data class Unavailable(val reason: String) : Screenshot()
}

/** The field that has input focus. [text] is "" while it shows its hint; a selection of -1 means unknown. */
data class TextField(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val password: Boolean = false,
    val ref: Any? = null,
)

/**
 * The Android side of every command, in dp. Implemented by the app over its accessibility service, and by fakes
 * in tests. Every call returns false or null instead of throwing when the phone cannot do it.
 */
interface PhoneActions {
    fun readiness(): Readiness

    /** Monotonic time of the latest window, content or scroll event: the settle wait watches it. */
    fun lastEventMs(): Long

    /** The whole display in dp, without reading any window. */
    fun displaySizeDp(): Point

    /** The app of the active window, without reading its content. */
    fun activePackage(): String?

    /** The apps of every window on the screen (split screen, dialogs over an app), without reading their content. */
    fun visiblePackages(): Set<String>

    suspend fun snapshot(): ScreenSnapshot?

    /** Returns how the tap went out (`click_action` or `gesture`), or null when it could not be delivered. */
    suspend fun tap(x: Double, y: Double, kind: TapKind, target: ScreenItem?): String?

    suspend fun swipe(fromX: Double, fromY: Double, toX: Double, toY: Double, durationMs: Long): Boolean

    suspend fun global(action: GlobalAction): Boolean

    /** Scrolls the largest scrollable view; false when there is none or it would not move. */
    suspend fun scroll(forward: Boolean): Boolean

    suspend fun launcherApps(): List<LauncherApp>

    suspend fun launch(app: LauncherApp): Boolean

    /** Packages of the default launcher (Home). */
    fun homePackages(): Set<String>

    suspend fun screenshot(maxSide: Int, quality: Double): Screenshot

    suspend fun screenshot(options: ScreenshotOptions): Screenshot = screenshot(options.maxSide, options.quality)

    suspend fun focusedField(): TextField?

    /** The same field read again, or null when it went away. */
    suspend fun reread(field: TextField): TextField?

    suspend fun setText(field: TextField, value: String, caret: Int): Boolean

    suspend fun paste(field: TextField, text: String, replaceAll: Boolean): Boolean

    /** Through the accessibility input method (Android 13+). */
    suspend fun imeCommit(field: TextField, text: String, replaceAll: Boolean): Boolean

    /**
     * Blind IME commit for apps that hide their accessibility tree (e.g. WeChat): no focused node is
     * visible, but the input connection still exists while the keyboard is up. Cannot read back, so the
     * caller must verify by screenshot. Returns false when there is no input connection.
     */
    suspend fun imeCommitBlind(text: String): Boolean = false

    suspend fun imeClearBlind(): ClearInputResult? = null

    suspend fun imeInputState(): InputFieldState? = null

    suspend fun ocrScreen(crop: CropRect? = null): OcrResult? = null

    fun deviceTelemetry(): DeviceTelemetry? = null

    suspend fun setWakeLock(enabled: Boolean?, mode: String?): Pair<Boolean, String>? = null

    suspend fun wakeScreen(keepOn: Boolean?, unlockSwipe: Boolean): Map<String, Any?>? = null

    suspend fun clipboardRead(): ClipboardResult? = null

    suspend fun clipboardWrite(text: String, sensitive: Boolean): Boolean = false

    suspend fun openPage(req: OpenPageRequest): OpenPageResult = OpenPageResult(false, "unsupported")

    suspend fun saveMedia(bytes: ByteArray, filename: String, mimeType: String, album: String?): SavedMediaResult =
        SavedMediaResult(false, error = "unsupported")

    suspend fun downloadUrl(url: String): Pair<ByteArray, String>? = null

    suspend fun listGallery(limit: Int): List<GalleryItem> = emptyList()

    suspend fun readGalleryFile(id: String): Triple<ByteArray, String, String>? = null

    fun activeStatusBarNotifications(): List<CapturedNotification> = emptyList()

    fun configureNotifications(pushEnabled: Boolean?, watchPackages: Set<String>?, sessionId: String?): Map<String, Any?> = emptyMap()

    /** Returns how Enter went out, or null when the field takes no Enter. */
    suspend fun enter(field: TextField): String?

    /** Returns how the key went out, or null when this phone cannot press it. */
    suspend fun key(action: KeyAction, field: TextField?): String?
}
