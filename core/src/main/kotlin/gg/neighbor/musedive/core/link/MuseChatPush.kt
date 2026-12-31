// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import gg.neighbor.musedive.core.command.CapturedNotification
import gg.neighbor.musedive.core.muse.MuseHeader
import gg.neighbor.musedive.core.muse.MuseJson
import gg.neighbor.musedive.core.muse.MuseServiceType
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Sends proactive text pushes (new WeChat/Douyin messages, critical phone alerts) over the existing
 * authenticated Muse VM DAEMON channel (`POST /chat/stream`), using the same wire format as [VoiceTurn].
 */
object MuseChatPush {
    fun buildBody(chat: UUID, nodeId: String, message: String): ByteArray {
        val body = buildJsonObject {
            put("session_id", JsonPrimitive(chat.toString()))
            put("node_id", JsonPrimitive(nodeId))
            put("message", JsonPrimitive(message))
            put("output_modality", JsonPrimitive("text"))
            put("device", JsonPrimitive("mcu-wearable"))
            put("items", JsonArray(emptyList()))
        }
        return MuseJson.sorted(body).encodeToByteArray()
    }

    suspend fun sendText(
        session: GadgetSession,
        chat: UUID,
        nodeId: String,
        message: String,
        timeoutMs: Long = 15_000L,
        newRequestId: () -> String = { "musedive-push-" + UUID.randomUUID() },
    ): Boolean {
        val headers = listOf(
            MuseHeader("x-request-id", newRequestId()),
            MuseHeader("x-app-id", "hatch-web"),
            MuseHeader("content-type", "application/json"),
            MuseHeader("accept", "application/json"),
        )
        val reply = session.request(
            method = "POST",
            path = "/chat/stream",
            body = buildBody(chat, nodeId, message),
            service = MuseServiceType.DAEMON,
            headers = headers,
            timeoutMs = timeoutMs,
        )
        return reply != null && reply.status in 200..299
    }

    fun formatNotifications(items: List<CapturedNotification>): String {
        if (items.isEmpty()) return ""
        if (items.size == 1) {
            val n = items[0]
            val head = if (n.isGroup && n.conversation != n.sender) {
                "[手机新消息 | ${n.appName}] ${n.conversation} - ${n.sender}: ${n.text}"
            } else {
                "[手机新消息 | ${n.appName}] ${n.sender}: ${n.text}"
            }
            return "$head (notif_id=${n.id})"
        }
        val apps = items.map { it.appName }.distinct().joinToString("/")
        val sb = StringBuilder("[手机新消息 ×${items.size} | $apps]\n")
        for (n in items) {
            val line = if (n.isGroup && n.conversation != n.sender) {
                "- [${n.appName}] ${n.conversation} / ${n.sender}: ${n.text} (notif_id=${n.id})"
            } else {
                "- [${n.appName}] ${n.sender}: ${n.text} (notif_id=${n.id})"
            }
            sb.appendLine(line)
        }
        return sb.toString().trimEnd()
    }
}
