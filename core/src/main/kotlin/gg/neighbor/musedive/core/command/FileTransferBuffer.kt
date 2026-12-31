// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import java.io.ByteArrayOutputStream

/** Assembles chunked binary transfers (e.g. images larger than the 256 KiB control budget). */
class FileTransferBuffer(
    private val clock: Clock,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxFileBytes: Int = MAX_FILE_BYTES,
) {
    sealed class Result {
        data class Incomplete(val received: Int, val total: Int) : Result()
        class Complete(val bytes: ByteArray, val filename: String, val mimeType: String) : Result()
        data class Error(val message: String) : Result()
    }

    private class Pending(
        val total: Int,
        val filename: String,
        val mimeType: String,
        val chunks: Array<ByteArray?> = arrayOfNulls(total),
        var receivedBytes: Int = 0,
        var updatedAtMs: Long = 0L,
    )

    private val guard = Any()
    private val transfers = LinkedHashMap<String, Pending>()

    fun putChunk(
        transferId: String,
        index: Int,
        total: Int,
        data: ByteArray,
        filename: String,
        mimeType: String,
    ): Result = synchronized(guard) {
        val now = clock.nowMs()
        evictLocked(now)
        if (total !in 1..MAX_CHUNKS) return Result.Error("total_chunks must be 1..$MAX_CHUNKS")
        if (index !in 0 until total) return Result.Error("chunk_index out of range: $index/$total")
        val p = transfers.getOrPut(transferId) {
            Pending(total, filename, mimeType, updatedAtMs = now)
        }
        if (p.total != total) return Result.Error("chunk total mismatch for $transferId")
        val prevSize = p.chunks[index]?.size ?: 0
        val newTotal = p.receivedBytes - prevSize + data.size
        if (newTotal > maxFileBytes) {
            transfers.remove(transferId)
            return Result.Error("file exceeds maximum allowed size ($maxFileBytes bytes)")
        }
        p.chunks[index] = data
        p.receivedBytes = newTotal
        p.updatedAtMs = now
        val count = p.chunks.count { it != null }
        if (count < p.total) return Result.Incomplete(count, p.total)
        val out = ByteArrayOutputStream(p.receivedBytes)
        p.chunks.forEach { chunk -> if (chunk != null) out.write(chunk) }
        transfers.remove(transferId)
        Result.Complete(out.toByteArray(), p.filename, p.mimeType)
    }

    private fun evictLocked(now: Long) {
        val it = transfers.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value.updatedAtMs > ttlMs) it.remove()
        }
    }

    companion object {
        const val DEFAULT_TTL_MS = 120_000L
        const val MAX_FILE_BYTES = 20 * 1024 * 1024
        const val MAX_CHUNKS = 512
    }
}
