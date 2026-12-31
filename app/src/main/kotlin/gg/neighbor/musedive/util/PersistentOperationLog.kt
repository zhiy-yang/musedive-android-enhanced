// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.util

import android.content.Context
import gg.neighbor.musedive.core.command.OperationLog
import gg.neighbor.musedive.core.command.OperationLogEntry
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Wraps core [OperationLog] with JSONL persistence in `filesDir/operation_log.jsonl`. */
object PersistentOperationLog {
    private const val FILE_NAME = "operation_log.jsonl"
    private const val MAX_ENTRIES = 500
    private const val TRIM_AT_LINES = 600

    fun create(context: Context): OperationLog {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writeLock = Any()

        val log = OperationLog(
            maxEntries = MAX_ENTRIES,
            onPersist = { entry ->
                ioScope.launch {
                    synchronized(writeLock) {
                        runCatching {
                            file.appendText(entry.toJsonLine() + "\n")
                            val lines = file.readLines()
                            if (lines.size > TRIM_AT_LINES) {
                                file.writeText(lines.takeLast(MAX_ENTRIES).joinToString("\n") + "\n")
                            }
                        }
                    }
                }
            },
            onClearPersist = {
                ioScope.launch {
                    synchronized(writeLock) {
                        runCatching { if (file.exists()) file.writeText("") }
                    }
                }
            },
        )

        ioScope.launch {
            val loaded = synchronized(writeLock) {
                runCatching {
                    if (!file.exists()) emptyList()
                    else file.readLines().takeLast(MAX_ENTRIES).mapNotNull(OperationLogEntry::fromJsonLine)
                }.getOrDefault(emptyList())
            }
            if (loaded.isNotEmpty()) log.loadInitial(loaded)
        }
        return log
    }
}
