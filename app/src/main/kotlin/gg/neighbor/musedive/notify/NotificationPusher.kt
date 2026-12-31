// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.notify

import android.content.Context
import gg.neighbor.musedive.core.command.CapturedNotification
import gg.neighbor.musedive.core.link.GadgetSession
import gg.neighbor.musedive.core.link.MuseChatPush
import gg.neighbor.musedive.museDive
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Coalesces incoming watched notifications over a short window, queues them offline, and pushes
 * them proactively to Muse over the existing DAEMON chat channel + uploads a JSON snapshot.
 */
class NotificationPusher(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sessionProvider: () -> GadgetSession?,
    private val nodeIdProvider: () -> String?,
) {
    private val guard = Any()
    private val pending = ArrayDeque<CapturedNotification>()
    private var flushJob: Job? = null

    fun enqueue(n: CapturedNotification) {
        if (!context.museDive.prefs.notifyPushEnabled.value) return
        synchronized(guard) {
            pending.addLast(n)
            while (pending.size > MAX_QUEUE) pending.removeFirst()
            flushJob?.cancel()
            flushJob = scope.launch {
                delay(COALESCE_MS)
                flush()
            }
        }
    }

    fun onConnected() {
        scope.launch {
            delay(1_000L)
            flush()
        }
    }

    suspend fun pushAlert(text: String): Boolean {
        val session = sessionProvider()?.takeIf { it.isRegistered } ?: return false
        val nodeId = nodeIdProvider() ?: return false
        val chat = resolveChatId() ?: return false
        return MuseChatPush.sendText(session, chat, nodeId, text)
    }

    private suspend fun flush() {
        val session = sessionProvider()?.takeIf { it.isRegistered } ?: return
        val nodeId = nodeIdProvider() ?: return
        val batch = synchronized(guard) {
            if (pending.isEmpty()) return
            pending.toList().also { pending.clear() }
        }
        val chat = resolveChatId()
        if (chat != null) {
            val message = MuseChatPush.formatNotifications(batch)
            val sent = MuseChatPush.sendText(session, chat, nodeId, message)
            if (!sent) {
                synchronized(guard) {
                    batch.asReversed().forEach { pending.addFirst(it) }
                    while (pending.size > MAX_QUEUE) pending.removeFirst()
                }
            }
        }
        // Also upload the latest snapshot file for pull-style inspection.
        val recent = context.museDive.notifications.query(limit = 30, markRead = false)
        val payload = buildJsonObject {
            put("notifications", JsonArray(recent.map { it.toJson() }))
            put("unread_count", JsonPrimitive(context.museDive.notifications.unreadCount()))
            put("updated_at_ms", JsonPrimitive(System.currentTimeMillis()))
        }
        runCatching {
            session.uploadFile(
                "gadget-data/android-notifications.json",
                payload.toString().encodeToByteArray(),
                "android-notifications.json",
                "application/json",
            )
        }
    }

    private fun resolveChatId(): UUID? {
        val prefs = context.museDive.prefs
        val custom = prefs.notifyChatSessionId
        if (!custom.isNullOrBlank()) {
            runCatching { UUID.fromString(custom) }.getOrNull()?.let { return it }
        }
        return prefs.voiceChat()
    }

    companion object {
        private const val COALESCE_MS = 1_200L
        private const val MAX_QUEUE = 20
    }
}
