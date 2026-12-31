// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Detailed operation audit log kept locally on the phone for troubleshooting. */
data class OperationLogEntry(
    val id: Long,
    val timestampMs: Long,
    val timeIso: String,
    val command: String,
    val summary: String,
    val paramsSummary: String,
    val app: String? = null,
    val ok: Boolean,
    val error: String? = null,
    val durationMs: Long = 0L,
    val lockOwner: String? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("timestamp_ms", JsonPrimitive(timestampMs))
        put("time_iso", JsonPrimitive(timeIso))
        put("command", JsonPrimitive(command))
        put("summary", JsonPrimitive(summary))
        put("params_summary", JsonPrimitive(paramsSummary))
        app?.let { put("app", JsonPrimitive(it)) }
        put("ok", JsonPrimitive(ok))
        error?.let { put("error", JsonPrimitive(it)) }
        put("duration_ms", JsonPrimitive(durationMs))
        lockOwner?.let { put("lock_owner", JsonPrimitive(it)) }
    }

    fun toJsonLine(): String = toJson().toString()

    companion object {
        private val isoFmt: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneOffset.UTC)

        fun formatIso(epochMs: Long): String = isoFmt.format(Instant.ofEpochMilli(epochMs))

        fun fromJsonLine(line: String): OperationLogEntry? = runCatching {
            val obj = Json.parseToJsonElement(line).jsonObject
            OperationLogEntry(
                id = obj["id"]?.jsonPrimitive?.longOrNull ?: return null,
                timestampMs = obj["timestamp_ms"]?.jsonPrimitive?.longOrNull ?: 0L,
                timeIso = obj["time_iso"]?.jsonPrimitive?.content.orEmpty(),
                command = obj["command"]?.jsonPrimitive?.content ?: return null,
                summary = obj["summary"]?.jsonPrimitive?.content.orEmpty(),
                paramsSummary = obj["params_summary"]?.jsonPrimitive?.content.orEmpty(),
                app = obj["app"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() },
                ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true,
                error = obj["error"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() },
                durationMs = obj["duration_ms"]?.jsonPrimitive?.longOrNull ?: 0L,
                lockOwner = obj["lock_owner"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() },
            )
        }.getOrNull()
    }
}

class OperationLog(
    private val maxEntries: Int = 500,
    private val nowWallMs: () -> Long = { System.currentTimeMillis() },
    private val onPersist: ((OperationLogEntry) -> Unit)? = null,
    private val onClearPersist: (() -> Unit)? = null,
) {
    private val seq = AtomicLong(1L)
    private val _entries = MutableStateFlow<List<OperationLogEntry>>(emptyList())
    val entries: StateFlow<List<OperationLogEntry>> = _entries.asStateFlow()

    fun loadInitial(loaded: List<OperationLogEntry>) {
        val sorted = loaded.sortedByDescending { it.id }.take(maxEntries)
        val maxId = sorted.maxOfOrNull { it.id } ?: 0L
        seq.set(maxId + 1L)
        _entries.value = sorted
    }

    fun record(
        command: String,
        params: JsonObject,
        app: String?,
        ok: Boolean,
        error: String?,
        durationMs: Long,
        lockOwner: String?,
    ): OperationLogEntry {
        val now = nowWallMs()
        val entry = OperationLogEntry(
            id = seq.getAndIncrement(),
            timestampMs = now,
            timeIso = OperationLogEntry.formatIso(now),
            command = command,
            summary = summarize(command, params),
            paramsSummary = sanitizeParams(params),
            app = app,
            ok = ok,
            error = error?.take(200),
            durationMs = durationMs,
            lockOwner = lockOwner,
        )
        _entries.update { (listOf(entry) + it).take(maxEntries) }
        onPersist?.invoke(entry)
        return entry
    }

    fun query(limit: Int = 50, commandFilter: String? = null, onlyErrors: Boolean = false): List<OperationLogEntry> {
        val cmd = commandFilter?.trim()?.lowercase()?.ifEmpty { null }
        val cap = limit.coerceIn(1, maxEntries)
        return _entries.value.asSequence()
            .filter { (!onlyErrors || !it.ok) && (cmd == null || it.command.lowercase().contains(cmd)) }
            .take(cap)
            .toList()
    }

    fun clear() {
        _entries.value = emptyList()
        onClearPersist?.invoke()
    }

    companion object {
        private val SECRET_KEYS = setOf("password", "lock_token", "token")

        fun sanitizeParams(params: JsonObject): String {
            if (params.isEmpty()) return ""
            return params.entries.joinToString(", ") { (k, v) ->
                val raw = if (v is JsonPrimitive) v.content else v.toString()
                val shown = when {
                    k == "data_base64" -> "<base64 ${raw.length} chars>"
                    k in SECRET_KEYS -> "<redacted>"
                    raw.length > 80 -> raw.take(80) + "…"
                    else -> raw
                }
                "$k=$shown"
            }.take(300)
        }

        fun summarize(command: String, params: JsonObject): String {
            val p = Params(params)
            return when (command) {
                "phone.tap" -> p.label()?.let { "tap \"$it\"" }
                    ?: "tap (${p.int("x") ?: "?"}, ${p.int("y") ?: "?"})"
                "phone.type" -> {
                    val txt = p.string("text").orEmpty().let { if (it.length > 40) it.take(40) + "…" else it }
                    val enter = if (p.flag("enter") == true) " enter=true" else ""
                    val clear = if (p.flag("clear") == true) " clear=true" else ""
                    "type \"$txt\"$clear$enter"
                }
                "phone.send_message" -> {
                    val txt = p.string("text").orEmpty().let { if (it.length > 40) it.take(40) + "…" else it }
                    "send \"$txt\""
                }
                "phone.key" -> "key ${p.string("key").orEmpty()}"
                "phone.open" -> "open ${p.string("name").orEmpty()}"
                "phone.open_page" -> p.string("chat")?.let { "open_page chat=\"$it\"" }
                    ?: p.int("notification_id")?.let { "open_page notif#$it" }
                    ?: p.string("uri")?.let { "open_page uri=$it" }
                    ?: "open_page ${p.string("package").orEmpty()}"
                "phone.swipe" -> p.string("direction")?.let { "swipe $it" }
                    ?: "swipe (${p.int("from_x") ?: "?"},${p.int("from_y") ?: "?"})->(${p.int("to_x") ?: "?"},${p.int("to_y") ?: "?"})"
                "phone.wakelock" -> "wakelock enabled=${p.flag("enabled") ?: "status"} mode=${p.string("mode") ?: "dim"}"
                "phone.wake" -> "wake keep_on=${p.flag("keep_on") ?: "auto"}"
                "phone.lock" -> "lock ${p.string("action") ?: "status"} owner=${p.string("owner") ?: ""}".trim()
                "phone.clipboard" -> "clipboard ${p.string("action") ?: "read"}"
                "phone.save_image" -> "save_image ${p.string("filename") ?: p.string("url")?.take(30) ?: "chunk"}"
                "phone.upload_media" -> "upload_media ${p.string("action") ?: "list"}"
                "phone.notifications" -> "notifications ${p.string("action") ?: "list"}"
                "phone.ocr" -> "ocr${p.string("crop")?.let { " crop=$it" } ?: ""}"
                "phone.screen" -> buildString {
                    append("screen")
                    if (p.flag("compact") == true) append(" compact")
                    if (p.flag("diff_only") == true) append(" diff")
                    if (p.flag("include_image") == false) append(" text-only")
                }
                else -> command.removePrefix("phone.")
            }
        }
    }
}
