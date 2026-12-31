// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** A captured notification from WeChat, Douyin, or another watched app. */
data class CapturedNotification(
    val id: Long,
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val sender: String,
    val conversation: String,
    val text: String,
    val isGroup: Boolean,
    val timestampMs: Long,
    val timeIso: String,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("package", JsonPrimitive(packageName))
        put("app", JsonPrimitive(appName))
        put("title", JsonPrimitive(title))
        put("sender", JsonPrimitive(sender))
        put("conversation", JsonPrimitive(conversation))
        put("text", JsonPrimitive(text))
        put("is_group", JsonPrimitive(isGroup))
        put("timestamp_ms", JsonPrimitive(timestampMs))
        put("time_iso", JsonPrimitive(timeIso))
    }
}

class NotificationStore(
    private val maxEntries: Int = 100,
    private val nowWallMs: () -> Long = { System.currentTimeMillis() },
) {
    private val seq = AtomicLong(1L)
    private val guard = Any()
    private val items = ArrayDeque<CapturedNotification>()
    private val _latest = MutableStateFlow<List<CapturedNotification>>(emptyList())
    val latest: StateFlow<List<CapturedNotification>> = _latest.asStateFlow()

    @Volatile var lastSeenId: Long = 0L
        private set

    fun record(
        key: String,
        packageName: String,
        appName: String,
        title: String,
        sender: String,
        conversation: String,
        text: String,
        isGroup: Boolean,
        timestampMs: Long = nowWallMs(),
    ): CapturedNotification? = synchronized(guard) {
        val cleanTitle = title.trim()
        val cleanText = text.trim()
        if (cleanTitle.isEmpty() && cleanText.isEmpty()) return null
        val dup = items.any {
            it.packageName == packageName &&
                it.title == cleanTitle &&
                it.text == cleanText &&
                kotlin.math.abs(timestampMs - it.timestampMs) < DEDUP_WINDOW_MS
        }
        if (dup) return null
        val entry = CapturedNotification(
            id = seq.getAndIncrement(),
            key = key,
            packageName = packageName,
            appName = appName,
            title = cleanTitle,
            sender = sender.trim().ifEmpty { cleanTitle },
            conversation = conversation.trim().ifEmpty { cleanTitle },
            text = cleanText,
            isGroup = isGroup,
            timestampMs = timestampMs,
            timeIso = OperationLogEntry.formatIso(timestampMs),
        )
        items.addFirst(entry)
        while (items.size > maxEntries) items.removeLast()
        _latest.value = items.toList()
        entry
    }

    fun query(packageFilter: String? = null, sinceId: Long? = null, limit: Int = 20, markRead: Boolean = false): List<CapturedNotification> =
        synchronized(guard) {
            val allowed = expandAlias(packageFilter)
            val cap = limit.coerceIn(1, maxEntries)
            val out = items.asSequence()
                .filter { allowed == null || it.packageName in allowed }
                .filter { sinceId == null || it.id > sinceId }
                .take(cap)
                .toList()
            if (markRead && out.isNotEmpty()) {
                val maxId = out.maxOf { it.id }
                if (maxId > lastSeenId) lastSeenId = maxId
            }
            out
        }

    fun recentForPackage(packageName: String, limit: Int = 5): List<CapturedNotification> = synchronized(guard) {
        items.asSequence().filter { it.packageName == packageName }.take(limit.coerceIn(1, 20)).toList()
    }

    fun findById(id: Long): CapturedNotification? = synchronized(guard) {
        items.firstOrNull { it.id == id }
    }

    fun findLatestByChat(chatName: String, packageFilter: String? = null): CapturedNotification? = synchronized(guard) {
        val needle = chatName.trim().lowercase()
        if (needle.isEmpty()) return null
        val allowed = expandAlias(packageFilter)
        items.firstOrNull { n ->
            (allowed == null || n.packageName in allowed) &&
                (n.conversation.lowercase() == needle || n.title.lowercase() == needle || n.sender.lowercase() == needle)
        } ?: items.firstOrNull { n ->
            (allowed == null || n.packageName in allowed) &&
                (n.conversation.lowercase().contains(needle) || n.title.lowercase().contains(needle) || n.sender.lowercase().contains(needle))
        }
    }

    fun unreadCount(): Int = synchronized(guard) {
        items.count { it.id > lastSeenId }
    }

    fun clear() = synchronized(guard) {
        items.clear()
        _latest.value = emptyList()
        lastSeenId = seq.get() - 1L
    }

    companion object {
        const val DEDUP_WINDOW_MS = 5_000L
        const val PKG_WECHAT = "com.tencent.mm"
        const val PKG_DOUYIN = "com.ss.android.ugc.aweme"
        const val PKG_DOUYIN_LITE = "com.ss.android.ugc.aweme.lite"

        val DEFAULT_WATCH_PACKAGES: Set<String> = setOf(PKG_WECHAT, PKG_DOUYIN, PKG_DOUYIN_LITE)

        fun expandAlias(filter: String?): Set<String>? {
            val f = filter?.trim()?.lowercase()?.ifEmpty { null } ?: return null
            return when (f) {
                "wechat", "weixin", "wx", "微信" -> setOf(PKG_WECHAT)
                "douyin", "tiktok", "dy", "抖音" -> setOf(PKG_DOUYIN, PKG_DOUYIN_LITE)
                "all" -> null
                else -> setOf(filter.trim())
            }
        }

        fun friendlyAppName(packageName: String): String = when (packageName) {
            PKG_WECHAT -> "微信"
            PKG_DOUYIN -> "抖音"
            PKG_DOUYIN_LITE -> "抖音极速版"
            else -> packageName.substringAfterLast('.')
        }

        /** Parses WeChat group notification patterns like `"[3条] 张三: 你好"` into (sender, message, isGroup). */
        fun parseWeChatMessage(title: String, rawText: String): Triple<String, String, Boolean> {
            val stripped = rawText.replace(Regex("^\\[\\d+条\\]\\s*"), "").trim()
            val colonIdx = stripped.indexOf(':')
            val cnColonIdx = stripped.indexOf('：')
            val splitAt = when {
                colonIdx in 1..20 && (cnColonIdx < 0 || colonIdx < cnColonIdx) -> colonIdx
                cnColonIdx in 1..20 -> cnColonIdx
                else -> -1
            }
            if (splitAt > 0) {
                val sender = stripped.substring(0, splitAt).trim()
                val msg = stripped.substring(splitAt + 1).trim()
                if (sender.isNotEmpty() && msg.isNotEmpty() && !sender.equals("http", ignoreCase = true) && !sender.equals("https", ignoreCase = true)) {
                    return Triple(sender, msg, true)
                }
            }
            return Triple(title.trim(), stripped.ifEmpty { rawText.trim() }, false)
        }
    }
}
