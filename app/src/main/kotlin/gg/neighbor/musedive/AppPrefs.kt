// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive

import android.content.Context
import java.util.UUID
import gg.neighbor.musedive.core.command.NotificationStore
import gg.neighbor.musedive.core.command.OwnerPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The owner's choices. Nothing secret lives here (pairing tokens are in [gg.neighbor.musedive.link.PairingStore]). */
class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var setupStep: String?
        get() = prefs.getString("setup_step", null)
        set(value) = prefs.edit().putString("setup_step", value).apply()

    // Persist before sending the first note so a process restart cannot split the conversation.
    @Synchronized
    fun voiceChat(): UUID? {
        val key = "voice_side_chat"
        val saved = prefs.getString(key, null)
        if (saved != null) return runCatching { UUID.fromString(saved) }.getOrNull()
            ?.takeIf { it.version() == 4 && it.variant() == 2 && it.toString() == saved }
        val id = UUID.randomUUID()
        return id.takeIf { prefs.edit().putString(key, id.toString()).commit() }
    }

    private val resident = MutableStateFlow(prefs.getBoolean("resident", true))
    val showAvatar = resident.asStateFlow()

    fun setAvatar(value: Boolean) {
        prefs.edit().putBoolean("resident", value).apply()
        resident.value = value
    }

    private val _policy = MutableStateFlow(
        OwnerPolicy(prefs.getBoolean(PAUSED, false), prefs.getStringSet(BLOCKED, emptySet()).orEmpty().toSet()),
    )
    val policy: StateFlow<OwnerPolicy> = _policy.asStateFlow()

    private val _agreed = MutableStateFlow(prefs.getBoolean(AGREED, false))
    /** The prominent disclosure was accepted; no accessibility step comes before it. */
    val agreed: StateFlow<Boolean> = _agreed.asStateFlow()

    /** The owner pressed Start and has not quit: the link comes back after a reboot. */
    var shouldRun: Boolean
        get() = prefs.getBoolean(SHOULD_RUN, false)
        set(value) = prefs.edit().putBoolean(SHOULD_RUN, value).apply()

    private val _keepScreenOn = MutableStateFlow(prefs.getBoolean(KEEP_SCREEN_ON, false))
    val keepScreenOn: StateFlow<Boolean> = _keepScreenOn.asStateFlow()

    var keepScreenMode: String
        get() = prefs.getString(KEEP_SCREEN_MODE, "dim") ?: "dim"
        set(value) = prefs.edit().putString(KEEP_SCREEN_MODE, value).apply()

    fun setKeepScreenOn(enabled: Boolean, mode: String = keepScreenMode) {
        val safeMode = if (mode == "bright") "bright" else "dim"
        prefs.edit().putBoolean(KEEP_SCREEN_ON, enabled).putString(KEEP_SCREEN_MODE, safeMode).apply()
        _keepScreenOn.value = enabled
    }

    private val _notifyPushEnabled = MutableStateFlow(prefs.getBoolean(NOTIFY_PUSH_ENABLED, true))
    val notifyPushEnabled: StateFlow<Boolean> = _notifyPushEnabled.asStateFlow()

    fun setNotifyPushEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(NOTIFY_PUSH_ENABLED, enabled).apply()
        _notifyPushEnabled.value = enabled
    }

    private val _notifyWatchPackages = MutableStateFlow(
        prefs.getStringSet(NOTIFY_WATCH_PKGS, NotificationStore.DEFAULT_WATCH_PACKAGES)
            ?.takeIf { it.isNotEmpty() }?.toSet() ?: NotificationStore.DEFAULT_WATCH_PACKAGES,
    )
    val notifyWatchPackages: StateFlow<Set<String>> = _notifyWatchPackages.asStateFlow()

    fun setNotifyWatchPackages(packages: Set<String>) {
        val clean = if (packages.isEmpty()) NotificationStore.DEFAULT_WATCH_PACKAGES else packages
        prefs.edit().putStringSet(NOTIFY_WATCH_PKGS, clean).apply()
        _notifyWatchPackages.value = clean
    }

    var notifyChatSessionId: String?
        get() = prefs.getString(NOTIFY_CHAT_SESSION, null)?.takeIf { it.isNotBlank() }
        set(value) = prefs.edit().putString(NOTIFY_CHAT_SESSION, value?.trim()).apply()

    fun setPaused(paused: Boolean) {
        prefs.edit().putBoolean(PAUSED, paused).apply()
        _policy.value = _policy.value.copy(paused = paused)
    }

    fun setBlocked(packages: Set<String>) {
        prefs.edit().putStringSet(BLOCKED, packages).apply()
        _policy.value = _policy.value.copy(blockedPackages = packages)
    }

    fun setAgreed(agreed: Boolean) {
        prefs.edit().putBoolean(AGREED, agreed).apply()
        _agreed.value = agreed
    }

    private companion object {
        const val PAUSED = "paused"
        const val BLOCKED = "blocked_packages"
        const val AGREED = "disclosure_agreed"
        const val SHOULD_RUN = "should_run"
        const val KEEP_SCREEN_ON = "keep_screen_on"
        const val KEEP_SCREEN_MODE = "keep_screen_mode"
        const val NOTIFY_PUSH_ENABLED = "notify_push_enabled"
        const val NOTIFY_WATCH_PKGS = "notify_watch_packages"
        const val NOTIFY_CHAT_SESSION = "notify_chat_session_id"
    }
}
