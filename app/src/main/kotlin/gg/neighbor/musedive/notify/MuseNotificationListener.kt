// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.notify

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import gg.neighbor.musedive.core.command.CapturedNotification
import gg.neighbor.musedive.core.command.NotificationStore
import gg.neighbor.musedive.core.command.OperationLogEntry
import gg.neighbor.musedive.keepalive.KeepAlive
import gg.neighbor.musedive.museDive
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Listens for incoming WeChat / Douyin (and configurable) notifications, stores previews,
 * caches contentIntents for direct chat jumping, triggers proactive push, and acts as a watchdog.
 */
class MuseNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onListenerConnected() {
        super.onListenerConnected()
        current = this
        scope.launch {
            while (isActive) {
                delay(WATCHDOG_MS)
                KeepAlive.ensureLinkRunning(this@MuseNotificationListener)
            }
        }
    }

    override fun onListenerDisconnected() {
        if (current === this) current = null
        scope.cancel()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (current === this) current = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val app = museDive
        if (pkg == packageName) return
        val watched = app.prefs.notifyWatchPackages.value
        if (pkg !in watched) return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val parsed = extract(sbn) ?: return
        if (parsed.text in IGNORED_TEXTS) return

        val saved = app.notifications.record(
            key = sbn.key,
            packageName = pkg,
            appName = NotificationStore.friendlyAppName(pkg),
            title = parsed.title,
            sender = parsed.sender,
            conversation = parsed.conversation,
            text = parsed.text,
            isGroup = parsed.isGroup,
            timestampMs = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
        ) ?: return

        notif.contentIntent?.let { pi ->
            cacheIntent(saved, pi)
        }
        onCaptured?.invoke(saved)
    }

    fun activeWatched(watched: Set<String>): List<CapturedNotification> {
        val list = runCatching { activeNotifications }.getOrNull() ?: return emptyList()
        val out = ArrayList<CapturedNotification>()
        var idx = -1L
        for (sbn in list) {
            val pkg = sbn.packageName ?: continue
            if (pkg !in watched) continue
            val notif = sbn.notification ?: continue
            if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) continue
            if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) continue
            val p = extract(sbn) ?: continue
            val ts = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
            out += CapturedNotification(
                id = idx--,
                key = sbn.key,
                packageName = pkg,
                appName = NotificationStore.friendlyAppName(pkg),
                title = p.title,
                sender = p.sender,
                conversation = p.conversation,
                text = p.text,
                isGroup = p.isGroup,
                timestampMs = ts,
                timeIso = OperationLogEntry.formatIso(ts),
            )
        }
        return out
    }

    private data class Parsed(val title: String, val sender: String, val conversation: String, val text: String, val isGroup: Boolean)

    private fun extract(sbn: StatusBarNotification): Parsed? {
        val notif = sbn.notification ?: return null
        val extras: Bundle = notif.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?.ifBlank { null }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val isGroupExtra = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)

        // Check MessagingStyle messages first if available.
        @Suppress("DEPRECATION")
        val msgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!msgs.isNullOrEmpty()) {
            val last = msgs.last() as? Bundle
            val msgText = last?.getCharSequence("text")?.toString()?.trim().orEmpty()
            val msgSender = last?.getCharSequence("sender")?.toString()?.trim().orEmpty()
            if (msgText.isNotEmpty()) {
                val conv = title.ifEmpty { msgSender }
                return Parsed(
                    title = conv,
                    sender = msgSender.ifEmpty { conv },
                    conversation = conv,
                    text = msgText.take(300),
                    isGroup = isGroupExtra || (msgSender.isNotEmpty() && msgSender != conv),
                )
            }
        }

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val plainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.ifEmpty { null } }
            ?.takeLast(2)
            ?.joinToString(" | ")
            .orEmpty()
        val ticker = notif.tickerText?.toString()?.trim().orEmpty()
        val body = bigText.ifEmpty { lines }.ifEmpty { plainText }.ifEmpty { ticker }.take(300)
        if (title.isEmpty() && body.isEmpty()) return null

        return if (sbn.packageName == NotificationStore.PKG_WECHAT) {
            val (sender, msg, looksGroup) = NotificationStore.parseWeChatMessage(title, body)
            Parsed(title, sender, title, msg, isGroupExtra || looksGroup)
        } else {
            Parsed(title, title, title, body, isGroupExtra)
        }
    }

    companion object {
        private const val WATCHDOG_MS = 30_000L
        private const val MAX_INTENTS = 60
        private val IGNORED_TEXTS = setOf("微信正在运行", "正在运行", "后台运行中")

        @Volatile var current: MuseNotificationListener? = null
            private set

        @Volatile var onCaptured: ((CapturedNotification) -> Unit)? = null

        private val intentById = ConcurrentHashMap<Long, PendingIntent>()
        private val intentByChat = ConcurrentHashMap<String, PendingIntent>()

        private fun cacheIntent(n: CapturedNotification, pi: PendingIntent) {
            intentById[n.id] = pi
            val key = "${n.packageName}:${n.conversation.lowercase()}"
            intentByChat[key] = pi
            if (intentById.size > MAX_INTENTS) {
                intentById.keys.minOrNull()?.let { intentById.remove(it) }
            }
            if (intentByChat.size > MAX_INTENTS) {
                intentByChat.keys.firstOrNull()?.let { intentByChat.remove(it) }
            }
        }

        fun intentForId(id: Long): PendingIntent? = intentById[id]

        fun intentForChat(pkg: String?, chat: String): PendingIntent? {
            val needle = chat.trim().lowercase()
            if (needle.isEmpty()) return null
            if (pkg != null) {
                intentByChat["$pkg:$needle"]?.let { return it }
            }
            return intentByChat.entries.firstOrNull { (k, _) ->
                (pkg == null || k.startsWith("$pkg:")) && k.substringAfter(':').contains(needle)
            }?.value
        }

        fun isEnabled(context: Context): Boolean {
            val cn = ComponentName(context, MuseNotificationListener::class.java).flattenToString()
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.split(':').any { it.equals(cn, ignoreCase = true) }
        }
    }
}
