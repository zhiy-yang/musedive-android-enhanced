// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.LinkResult
import java.util.Base64
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `phone.screen`, `camera.capture` and `device.health`. */
internal class ScreenCommands(
    private val phone: PhoneActions,
    private val results: ActionResults,
    private val owner: () -> OwnerPolicy,
    private val museConnected: () -> Boolean,
    /** Stores an image in the owner's Muse VM; returns its path there, or null. */
    private val upload: suspend (ByteArray) -> String?,
    private val notifications: NotificationStore = NotificationStore(),
    private val lock: CommandLock? = null,
) {
    suspend fun screen(raw: JsonObject, p: Params): JsonObject {
        val snap = results.readable() ?: return fail("could not read the screen")
        val payload = linkedMapOf<String, JsonElement>(
            "width" to JsonPrimitive(snap.width.roundToInt()),
            "height" to JsonPrimitive(snap.height.roundToInt()),
            "texts" to ScreenItems.toJson(snap.items),
        )
        if (snap.keyboardVisible) payload["keyboard_visible"] = JsonPrimitive(true)
        snap.packageName?.let { pkg ->
            payload["active_package"] = JsonPrimitive(pkg)
            val recent = notifications.recentForPackage(pkg, 5)
            if (recent.isNotEmpty()) payload["recent_notifications"] = JsonArray(recent.map { it.toJson() })
        }

        // Bundled offline text recognition when requested or when app hides its tree (e.g. WeChat).
        val ocrMode = p.string("ocr")?.lowercase()?.ifEmpty { null } ?: "auto"
        val needOcr = !owner().blocksAny(phone.visiblePackages()) && (
            ocrMode == "always" || (ocrMode == "auto" && snap.items.size <= 3 && snap.packageName != null)
            )
        if (needOcr) {
            val ocr = phone.ocrScreen(CropRect.fromParams(raw, "crop"))
            if (ocr != null) {
                payload["ocr_used"] = JsonPrimitive(true)
                payload["ocr_texts"] = ScreenItems.toJson(ocr.items)
                payload["ocr_duration_ms"] = JsonPrimitive(ocr.durationMs)
                if (ocr.headerGuess.isNotEmpty()) payload["header_guess"] = JsonPrimitive(ocr.headerGuess)
                if (ocr.inputAreaGuess.isNotEmpty()) payload["input_area_guess"] = JsonPrimitive(ocr.inputAreaGuess)
                if (snap.items.isEmpty()) payload["texts"] = ScreenItems.toJson(ocr.items)
            }
        }

        val inline = p.flag("include_image") != false
        val toVm = p.flag("upload") != false
        if (inline || toVm) {
            val compact = p.flag("compact") == true
            val opts = ScreenshotOptions(
                maxSide = (p.int("max_side") ?: if (compact) COMPACT_SIDE else SCREEN_SIDE).coerceIn(240, 1080),
                quality = (p.number("quality") ?: if (compact) COMPACT_QUALITY else SCREEN_QUALITY).coerceIn(0.2, 0.85),
                format = if (p.string("format")?.lowercase() == "webp") "webp" else "jpeg",
                cropDp = CropRect.fromParams(raw, "crop"),
                diffOnly = p.flag("diff_only") == true,
            )
            when (val shot = shot(opts)) {
                is Screenshot.Jpeg -> {
                    payload["bytes_size"] = JsonPrimitive(shot.bytes.size)
                    payload["image_width"] = JsonPrimitive(shot.width)
                    payload["image_height"] = JsonPrimitive(shot.height)
                    if (shot.diffCropped) payload["diff_cropped"] = JsonPrimitive(true)
                    shot.cropDp?.let { payload["crop_dp"] = it.toJson() }
                    shot.diffRatio?.let { payload["diff_ratio"] = JsonPrimitive(it) }
                    if (inline) {
                        payload["format"] = JsonPrimitive("${shot.format}-base64")
                        payload["data_base64"] = JsonPrimitive(Base64.getEncoder().encodeToString(shot.bytes))
                    }
                    if (toVm) upload(shot.bytes)?.let { payload["vm_image_path"] = JsonPrimitive(it) }
                }
                is Screenshot.Unchanged -> {
                    payload["unchanged"] = JsonPrimitive(true)
                    payload["diff_ratio"] = JsonPrimitive(shot.diffRatio)
                }
                is Screenshot.Unavailable -> payload["image_unavailable"] = JsonPrimitive(shot.reason)
            }
        }
        return LinkResult.ok(JsonObject(payload))
    }

    suspend fun capture(raw: JsonObject, p: Params): JsonObject {
        val quality = p.number("quality")?.coerceIn(0.2, 0.85) ?: 0.65
        val maxSide = (p.int("max_side") ?: CAPTURE_SIDE).coerceIn(240, 1080)
        val format = if (p.string("format")?.lowercase() == "webp") "webp" else "jpeg"
        val crop = CropRect.fromParams(raw, "crop")
        val diffOnly = p.flag("diff_only") == true
        return when (val shot = fittedShot(ScreenshotOptions(maxSide, quality, format, crop, diffOnly))) {
            is Screenshot.Jpeg -> LinkResult.ok(JsonObject(buildMap {
                put("format", JsonPrimitive("${shot.format}-base64"))
                put("data_base64", JsonPrimitive(Base64.getEncoder().encodeToString(shot.bytes)))
                put("width", JsonPrimitive(shot.width))
                put("height", JsonPrimitive(shot.height))
                put("bytes_size", JsonPrimitive(shot.bytes.size))
                if (shot.diffCropped) put("diff_cropped", JsonPrimitive(true))
                shot.cropDp?.let { put("crop_dp", it.toJson()) }
                shot.diffRatio?.let { put("diff_ratio", JsonPrimitive(it)) }
            }))
            is Screenshot.Unchanged -> LinkResult.ok(JsonObject(mapOf(
                "unchanged" to JsonPrimitive(true),
                "diff_ratio" to JsonPrimitive(shot.diffRatio),
            )))
            is Screenshot.Unavailable -> fail("camera.capture unavailable: ${shot.reason}")
        }
    }

    fun health(): JsonObject {
        val r = phone.readiness()
        val size = phone.displaySizeDp()
        val paused = owner().paused
        val map = linkedMapOf<String, JsonElement>(
            "ready" to JsonPrimitive(r.accessibility && !paused),
            "platform" to JsonPrimitive("android"),
            "sdk_int" to JsonPrimitive(r.sdkInt),
            "accessibility_enabled" to JsonPrimitive(r.accessibility),
            "screen_sharing" to JsonPrimitive(r.accessibility),
            "screenshot_supported" to JsonPrimitive(r.screenshotSupported),
            "ime_access" to JsonPrimitive(r.imeAccess),
            "muse_connected" to JsonPrimitive(museConnected()),
            "paused" to JsonPrimitive(paused),
            "screen_width" to JsonPrimitive(size.x.roundToInt()),
            "screen_height" to JsonPrimitive(size.y.roundToInt()),
        )
        phone.deviceTelemetry()?.let { map.putAll(it.toJsonMap()) }
        lock?.status()?.let { st ->
            map["lock_active"] = JsonPrimitive(st.locked)
            map["lock_owner"] = JsonPrimitive(st.owner.orEmpty())
            map["lock_remaining_ms"] = JsonPrimitive(st.remainingMs)
        }
        return LinkResult.ok(JsonObject(map))
    }

    private suspend fun shot(opts: ScreenshotOptions): Screenshot =
        if (owner().blocksAny(phone.visiblePackages())) Screenshot.Unavailable("blocked_app")
        else phone.screenshot(opts)

    /** Lower quality, then a smaller side, until the inline image fits Muse's control budget. */
    private suspend fun fittedShot(base: ScreenshotOptions): Screenshot {
        val tries = listOf(base) +
            FALLBACK_QUALITIES.filter { it < base.quality }.map { base.copy(quality = it) } +
            base.copy(maxSide = minOf(base.maxSide, FALLBACK_SIDE), quality = FALLBACK_QUALITIES.last())
        var last: Screenshot = Screenshot.Unavailable("failed")
        for (opts in tries) {
            last = shot(opts)
            if (last !is Screenshot.Jpeg || last.bytes.size <= INLINE_JPEG_BUDGET) return last
        }
        return last
    }

    companion object {
        const val SCREEN_SIDE = 768
        const val SCREEN_QUALITY = 0.62
        const val COMPACT_SIDE = 480
        const val COMPACT_QUALITY = 0.45
        const val CAPTURE_SIDE = 768
        const val INLINE_JPEG_BUDGET = 190_000
        private val FALLBACK_QUALITIES = listOf(0.5, 0.35)
        private const val FALLBACK_SIDE = 512
    }
}
