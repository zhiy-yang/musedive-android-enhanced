// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class CropRect(val x: Double, val y: Double, val w: Double, val h: Double) {
    fun toJson(): JsonObject = buildJsonObject {
        put("x", JsonPrimitive(x))
        put("y", JsonPrimitive(y))
        put("w", JsonPrimitive(w))
        put("h", JsonPrimitive(h))
    }

    companion object {
        fun parse(raw: String?): CropRect? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(',').mapNotNull { it.trim().toDoubleOrNull() }
            if (parts.size != 4) return null
            val (x, y, w, h) = parts
            if (w <= 0 || h <= 0) return null
            return CropRect(x.coerceAtLeast(0.0), y.coerceAtLeast(0.0), w, h)
        }

        fun fromParams(params: JsonObject, key: String = "crop"): CropRect? {
            val el = params[key] ?: return null
            return when (el) {
                is JsonPrimitive -> if (el.isString) parse(el.content) else null
                is JsonObject -> {
                    val x = el["x"]?.jsonPrimitive?.doubleOrNull ?: return null
                    val y = el["y"]?.jsonPrimitive?.doubleOrNull ?: return null
                    val w = el["w"]?.jsonPrimitive?.doubleOrNull ?: return null
                    val h = el["h"]?.jsonPrimitive?.doubleOrNull ?: return null
                    if (w > 0 && h > 0) CropRect(x.coerceAtLeast(0.0), y.coerceAtLeast(0.0), w, h) else null
                }
                else -> null
            }
        }
    }
}

data class ScreenshotOptions(
    val maxSide: Int = 768,
    val quality: Double = 0.62,
    val format: String = "jpeg",
    val cropDp: CropRect? = null,
    val diffOnly: Boolean = false,
)

data class DeviceTelemetry(
    val batteryPercent: Int,
    val charging: Boolean,
    val chargeSource: String,
    val batteryTempC: Double,
    val foregroundPackage: String?,
    val foregroundApp: String?,
    val screenOn: Boolean,
    val keyguardLocked: Boolean,
    val keyguardSecure: Boolean,
    val wakelockActive: Boolean,
    val wakelockMode: String,
    val vpnActive: Boolean,
    val networkType: String,
    val notificationListenerEnabled: Boolean,
    val batteryOptimizationIgnored: Boolean,
    val linkUptimeMs: Long,
    val reconnectCount: Int,
    val unreadNotificationsCount: Int,
    val activeLockOwner: String? = null,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    fun toJsonMap(): Map<String, kotlinx.serialization.json.JsonElement> = linkedMapOf(
        "battery_percent" to JsonPrimitive(batteryPercent),
        "charging" to JsonPrimitive(charging),
        "charge_source" to JsonPrimitive(chargeSource),
        "battery_temp_c" to JsonPrimitive(batteryTempC),
        "foreground_package" to JsonPrimitive(foregroundPackage.orEmpty()),
        "foreground_app" to JsonPrimitive(foregroundApp.orEmpty()),
        "screen_on" to JsonPrimitive(screenOn),
        "keyguard_locked" to JsonPrimitive(keyguardLocked),
        "keyguard_secure" to JsonPrimitive(keyguardSecure),
        "wakelock_active" to JsonPrimitive(wakelockActive),
        "wakelock_mode" to JsonPrimitive(wakelockMode),
        "vpn_active" to JsonPrimitive(vpnActive),
        "network_type" to JsonPrimitive(networkType),
        "notification_listener_enabled" to JsonPrimitive(notificationListenerEnabled),
        "battery_optimization_ignored" to JsonPrimitive(batteryOptimizationIgnored),
        "link_uptime_ms" to JsonPrimitive(linkUptimeMs),
        "reconnect_count" to JsonPrimitive(reconnectCount),
        "unread_notifications_count" to JsonPrimitive(unreadNotificationsCount),
        "active_lock_owner" to JsonPrimitive(activeLockOwner.orEmpty()),
        "timestamp_ms" to JsonPrimitive(timestampMs),
    )
}

data class InputFieldState(
    val source: String,
    val text: String,
    val isEmpty: Boolean,
    val length: Int,
    val selectionStart: Int = -1,
    val selectionEnd: Int = -1,
    val hint: String = "",
    val password: Boolean = false,
    val focused: Boolean = false,
    val keyboardVisible: Boolean = false,
    val activePackage: String? = null,
) {
    fun toJsonMap(): Map<String, kotlinx.serialization.json.JsonElement> = linkedMapOf(
        "source" to JsonPrimitive(source),
        "text" to JsonPrimitive(if (password) "" else text),
        "is_empty" to JsonPrimitive(isEmpty),
        "length" to JsonPrimitive(length),
        "selection_start" to JsonPrimitive(selectionStart),
        "selection_end" to JsonPrimitive(selectionEnd),
        "hint" to JsonPrimitive(hint),
        "password" to JsonPrimitive(password),
        "focused" to JsonPrimitive(focused),
        "keyboard_visible" to JsonPrimitive(keyboardVisible),
        "active_package" to JsonPrimitive(activePackage.orEmpty()),
    )
}

data class ClearInputResult(
    val cleared: Boolean,
    val beforeText: String,
    val afterText: String,
    val method: String,
)

data class ClipboardResult(val text: String, val hasText: Boolean, val source: String = "direct")

data class OpenPageRequest(
    val uri: String? = null,
    val packageName: String? = null,
    val activity: String? = null,
    val action: String? = null,
    val extras: Map<String, String> = emptyMap(),
    val chat: String? = null,
    val notificationId: Long? = null,
)

data class OpenPageResult(val ok: Boolean, val detail: String, val target: String? = null)

data class SavedMediaResult(
    val ok: Boolean,
    val uri: String? = null,
    val path: String? = null,
    val bytesSize: Int = 0,
    val error: String? = null,
)

data class GalleryItem(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val dateAddedSec: Long,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("name", JsonPrimitive(displayName))
        put("mime_type", JsonPrimitive(mimeType))
        put("size_bytes", JsonPrimitive(sizeBytes))
        put("date_added_sec", JsonPrimitive(dateAddedSec))
    }
}

data class OcrResult(
    val items: List<ScreenItem>,
    val headerGuess: String,
    val messagesGuess: List<String>,
    val inputAreaGuess: String,
    val widthDp: Double,
    val heightDp: Double,
    val durationMs: Long,
) {
    fun toJsonMap(recentNotifs: List<CapturedNotification> = emptyList()): Map<String, kotlinx.serialization.json.JsonElement> =
        linkedMapOf(
            "texts" to ScreenItems.toJson(items),
            "header_guess" to JsonPrimitive(headerGuess),
            "messages_guess" to JsonArray(messagesGuess.map(::JsonPrimitive)),
            "input_area_guess" to JsonPrimitive(inputAreaGuess),
            "width" to JsonPrimitive(widthDp),
            "height" to JsonPrimitive(heightDp),
            "ocr_duration_ms" to JsonPrimitive(durationMs),
            "recent_notifications" to JsonArray(recentNotifs.map { it.toJson() }),
        )
}
