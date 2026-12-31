// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import java.util.UUID

/** Exclusive session lock so background patrols and manual operations do not interleave. */
class CommandLock(
    private val clock: Clock,
    private val newToken: () -> String = { "lk_" + UUID.randomUUID().toString().replace("-", "").take(12) },
) {
    sealed class Result {
        data class Acquired(val token: String, val owner: String, val expiresAtMs: Long, val preemptedOwner: String? = null) : Result()
        data class Busy(val holder: String, val remainingMs: Long) : Result()
    }

    data class Status(val locked: Boolean, val owner: String? = null, val remainingMs: Long = 0L, val expiresAtMs: Long = 0L)

    private class Hold(val token: String, val owner: String, var ttlMs: Long, var expiresAtMs: Long)

    private val guard = Any()
    private var hold: Hold? = null

    private fun pruneLocked(now: Long) {
        val current = hold
        if (current != null && now >= current.expiresAtMs) hold = null
    }

    fun acquire(owner: String, ttlMs: Long = DEFAULT_TTL_MS, force: Boolean = false): Result = synchronized(guard) {
        val now = clock.nowMs()
        pruneLocked(now)
        val safeTtl = ttlMs.coerceIn(MIN_TTL_MS, MAX_TTL_MS)
        val safeOwner = owner.trim().ifEmpty { "default" }
        val current = hold
        if (current != null && !force && current.owner != safeOwner) {
            return Result.Busy(current.owner, (current.expiresAtMs - now).coerceAtLeast(0L))
        }
        val preempted = if (current != null && current.owner != safeOwner) current.owner else null
        val token = if (current != null && current.owner == safeOwner) current.token else newToken()
        val expires = now + safeTtl
        hold = Hold(token, safeOwner, safeTtl, expires)
        Result.Acquired(token, safeOwner, expires, preempted)
    }

    fun renew(token: String, ttlMs: Long? = null): Result = synchronized(guard) {
        val now = clock.nowMs()
        pruneLocked(now)
        val current = hold ?: return Result.Busy("none", 0L)
        if (current.token != token) return Result.Busy(current.owner, (current.expiresAtMs - now).coerceAtLeast(0L))
        val nextTtl = (ttlMs ?: current.ttlMs).coerceIn(MIN_TTL_MS, MAX_TTL_MS)
        current.ttlMs = nextTtl
        current.expiresAtMs = now + nextTtl
        Result.Acquired(current.token, current.owner, current.expiresAtMs)
    }

    fun release(token: String? = null, force: Boolean = false): Boolean = synchronized(guard) {
        val now = clock.nowMs()
        pruneLocked(now)
        val current = hold ?: return true
        if (force || (token != null && current.token == token)) {
            hold = null
            return true
        }
        return false
    }

    /** Returns null when permitted, or [Result.Busy] when another holder owns the lock. */
    fun check(token: String?): Result.Busy? = synchronized(guard) {
        val now = clock.nowMs()
        pruneLocked(now)
        val current = hold ?: return null
        if (token != null && current.token == token) {
            current.expiresAtMs = now + current.ttlMs
            return null
        }
        Result.Busy(current.owner, (current.expiresAtMs - now).coerceAtLeast(0L))
    }

    fun status(): Status = synchronized(guard) {
        val now = clock.nowMs()
        pruneLocked(now)
        val current = hold ?: return Status(locked = false)
        Status(true, current.owner, (current.expiresAtMs - now).coerceAtLeast(0L), current.expiresAtMs)
    }

    companion object {
        const val MIN_TTL_MS = 5_000L
        const val DEFAULT_TTL_MS = 30_000L
        const val MAX_TTL_MS = 180_000L
    }
}
