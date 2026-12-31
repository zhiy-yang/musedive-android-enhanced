// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.util

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.core.command.ClipboardResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Reads clipboard even on Android 10+ via a transient transparent focus-acquiring Activity when needed. */
class ClipboardBridgeActivity : Activity() {
    private var readDone = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || readDone) return
        readDone = true
        val res = ClipboardHelper.readDirect(this, "focus_bridge")
        ClipboardHelper.pendingRead?.complete(res)
        finish()
    }

    override fun onDestroy() {
        if (!readDone) {
            ClipboardHelper.pendingRead?.complete(ClipboardResult("", false, "bridge_cancelled"))
        }
        super.onDestroy()
    }
}

object ClipboardHelper {
    @Volatile internal var pendingRead: CompletableDeferred<ClipboardResult>? = null

    fun readDirect(context: Context, source: String = "direct"): ClipboardResult {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return ClipboardResult("", false, source)
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return ClipboardResult("", false, source)
        if (clip.itemCount == 0) return ClipboardResult("", false, source)
        val text = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
        return ClipboardResult(text, text.isNotEmpty(), source)
    }

    suspend fun read(context: Context): ClipboardResult {
        val direct = withContext(Dispatchers.Main) { readDirect(context, "direct") }
        if (direct.hasText || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return direct
        // On Android 10+, background apps receive null primaryClip unless they briefly gain window focus.
        val deferred = CompletableDeferred<ClipboardResult>()
        pendingRead = deferred
        val launcher: Context = PilotAccessibilityService.current ?: context.applicationContext
        val started = runCatching {
            launcher.startActivity(
                Intent(launcher, ClipboardBridgeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        }.isSuccess
        if (!started) {
            pendingRead = null
            return direct
        }
        return try {
            withTimeoutOrNull(2_000L) { deferred.await() } ?: direct
        } finally {
            pendingRead = null
        }
    }

    suspend fun write(context: Context, text: String, sensitive: Boolean): Boolean = withContext(Dispatchers.Main) {
        runCatching {
            val cm = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
            val clip = ClipData.newPlainText("MuseDive", text)
            if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
            }
            cm.setPrimaryClip(clip)
            true
        }.getOrDefault(false)
    }
}
