// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.LinkResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** `phone.wakelock`, `phone.wake`, `phone.lock`, `phone.notifications`, `phone.ocr`, `phone.logs`. */
internal class DeviceCommands(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val lock: CommandLock,
    private val notifications: NotificationStore,
    private val operationLog: OperationLog,
    private val owner: () -> OwnerPolicy,
) {
    suspend fun wakelock(p: Params): JsonObject {
        val enabled = p.flag("enabled")
        val mode = p.string("mode")?.lowercase()?.takeIf { it in setOf("dim", "bright") }
        val res = phone.setWakeLock(enabled, mode)
            ?: return fail("wakelock unavailable on this device")
        return LinkResult.ok(JsonObject(mapOf(
            "enabled" to JsonPrimitive(res.first),
            "mode" to JsonPrimitive(res.second),
        )))
    }

    suspend fun wake(p: Params): JsonObject {
        val keepOn = p.flag("keep_on")
        val unlockSwipe = p.flag("unlock_swipe") == true
        val res = phone.wakeScreen(keepOn, unlockSwipe)
            ?: return fail("could not wake screen")
        val map = LinkedHashMap<String, JsonElement>()
        res.forEach { (k, v) ->
            when (v) {
                is Boolean -> map[k] = JsonPrimitive(v)
                is Number -> map[k] = JsonPrimitive(v)
                is String -> map[k] = JsonPrimitive(v)
                null -> Unit
                else -> map[k] = JsonPrimitive(v.toString())
            }
        }
        return LinkResult.ok(JsonObject(map))
    }

    suspend fun lock(p: Params): JsonObject {
        val action = p.string("action")?.lowercase()?.ifEmpty { null } ?: "status"
        val ownerName = p.string("owner")?.trim()?.ifEmpty { null } ?: "default"
        val ttlMs = (p.int("ttl_s") ?: 30).coerceIn(5, 180) * 1000L
        val waitMs = (p.int("wait_s") ?: 0).coerceIn(0, 30) * 1000L
        val force = p.flag("force") == true
        return when (action) {
            "status" -> {
                val st = lock.status()
                LinkResult.ok(JsonObject(mapOf(
                    "locked" to JsonPrimitive(st.locked),
                    "owner" to JsonPrimitive(st.owner.orEmpty()),
                    "remaining_ms" to JsonPrimitive(st.remainingMs),
                )))
            }
            "acquire" -> return acquireLock(ownerName, ttlMs, waitMs, force)
            "renew" -> {
                val token = p.string("token") ?: return fail("phone.lock renew requires token")
                when (val res = lock.renew(token, if (p.int("ttl_s") != null) ttlMs else null)) {
                    is CommandLock.Result.Acquired -> LinkResult.ok(JsonObject(mapOf(
                        "renewed" to JsonPrimitive(true),
                        "owner" to JsonPrimitive(res.owner),
                        "remaining_ms" to JsonPrimitive((res.expiresAtMs - clock.nowMs()).coerceAtLeast(0L)),
                    )))
                    is CommandLock.Result.Busy -> fail("cannot renew lock held by ${res.holder}")
                }
            }
            "release" -> {
                val token = p.string("token")
                val ok = lock.release(token, force)
                if (ok) LinkResult.ok(JsonObject(mapOf("released" to JsonPrimitive(true))))
                else fail("cannot release lock: token mismatch (pass force=true to override)")
            }
            else -> fail("unknown lock action: $action (use acquire, renew, release, status)")
        }
    }

    private suspend fun acquireLock(ownerName: String, ttlMs: Long, waitMs: Long, force: Boolean): JsonObject {
        val deadline = clock.nowMs() + waitMs
        while (true) {
            when (val res = lock.acquire(ownerName, ttlMs, force)) {
                is CommandLock.Result.Acquired -> return LinkResult.ok(JsonObject(buildMap {
                    put("acquired", JsonPrimitive(true))
                    put("token", JsonPrimitive(res.token))
                    put("owner", JsonPrimitive(res.owner))
                    put("ttl_ms", JsonPrimitive(ttlMs))
                    res.preemptedOwner?.let { put("preempted_owner", JsonPrimitive(it)) }
                }))
                is CommandLock.Result.Busy -> {
                    if (clock.nowMs() >= deadline) {
                        return fail(
                            "lock busy: held by ${res.holder} (remaining_ms=${res.remainingMs})",
                            mapOf(
                                "acquired" to JsonPrimitive(false),
                                "holder" to JsonPrimitive(res.holder),
                                "remaining_ms" to JsonPrimitive(res.remainingMs),
                            ),
                        )
                    }
                    clock.sleep(200L)
                }
            }
        }
    }

    fun notifications(p: Params): JsonObject {
        val action = p.string("action")?.lowercase()?.ifEmpty { null } ?: "list"
        return when (action) {
            "clear" -> {
                notifications.clear()
                LinkResult.ok(JsonObject(mapOf("cleared" to JsonPrimitive(true))))
            }
            "active" -> {
                val filter = NotificationStore.expandAlias(p.string("package"))
                val active = phone.activeStatusBarNotifications()
                    .filter { filter == null || it.packageName in filter }
                LinkResult.ok(JsonObject(mapOf(
                    "notifications" to JsonArray(active.map { it.toJson() }),
                    "count" to JsonPrimitive(active.size),
                )))
            }
            "config" -> {
                val pushEnabled = p.flag("push_enabled")
                val watchRaw = p.string("watch_packages")
                val watchSet = watchRaw?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
                val sessionId = p.string("session_id")?.trim()?.ifEmpty { null }
                val res = phone.configureNotifications(pushEnabled, watchSet, sessionId)
                val map = LinkedHashMap<String, JsonElement>()
                res.forEach { (k, v) ->
                    when (v) {
                        is Boolean -> map[k] = JsonPrimitive(v)
                        is Number -> map[k] = JsonPrimitive(v)
                        is String -> map[k] = JsonPrimitive(v)
                        is Collection<*> -> map[k] = JsonArray(v.map { JsonPrimitive(it.toString()) })
                        null -> Unit
                        else -> map[k] = JsonPrimitive(v.toString())
                    }
                }
                LinkResult.ok(JsonObject(map))
            }
            "list" -> {
                val pkg = p.string("package")
                val sinceId = p.number("since_id")?.toLong()
                val limit = p.int("limit") ?: 20
                val markRead = p.flag("mark_read") != false
                val items = notifications.query(pkg, sinceId, limit, markRead)
                LinkResult.ok(JsonObject(mapOf(
                    "notifications" to JsonArray(items.map { it.toJson() }),
                    "count" to JsonPrimitive(items.size),
                    "unread_count" to JsonPrimitive(notifications.unreadCount()),
                    "latest_id" to JsonPrimitive(items.maxOfOrNull { it.id } ?: notifications.lastSeenId),
                )))
            }
            else -> fail("unknown notifications action: $action (use list, active, clear, config)")
        }
    }

    suspend fun ocr(raw: JsonObject, p: Params): JsonObject {
        if (owner().blocksAny(phone.visiblePackages())) return fail(ActionCommands.BLOCKED)
        val crop = CropRect.fromParams(raw, "crop")
        val ocr = phone.ocrScreen(crop) ?: return fail("OCR unavailable on this screen")
        val pkg = phone.activePackage()
        val recent = pkg?.let { notifications.recentForPackage(it, 5) }.orEmpty()
        return LinkResult.ok(JsonObject(ocr.toJsonMap(recent)))
    }

    fun logs(p: Params): JsonObject {
        val action = p.string("action")?.lowercase()?.ifEmpty { null } ?: "list"
        if (action == "clear") {
            operationLog.clear()
            return LinkResult.ok(JsonObject(mapOf("cleared" to JsonPrimitive(true))))
        }
        val limit = p.int("limit") ?: 50
        val cmd = p.string("command")
        val onlyErrors = p.flag("only_errors") == true
        val entries = operationLog.query(limit, cmd, onlyErrors)
        return LinkResult.ok(JsonObject(mapOf(
            "entries" to JsonArray(entries.map { it.toJson() }),
            "count" to JsonPrimitive(entries.size),
        )))
    }
}
