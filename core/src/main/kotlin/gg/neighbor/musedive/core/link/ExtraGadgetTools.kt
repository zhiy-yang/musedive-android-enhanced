// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Additional Android-side tools registered alongside the baseline [GadgetTools]. */
internal object ExtraGadgetTools {
    fun JsonObjectBuilder.addEnhancedTools() {
        tool("phone.wakelock",
            "Toggle or query screen keep-awake WakeLock (plus keep-screen-on overlay). Omit enabled to query status.", 15000,
            optional = {
                param("enabled", "boolean", "true to keep screen awake, false to allow sleep, omit to query.")
                param("mode", "string", "dim (default, lower power) or bright.")
            })
        tool("phone.wake",
            "Wake the phone screen remotely when it is off or dimmed, optionally enabling WakeLock or swiping up a non-secure lockscreen.", 15000,
            optional = {
                param("keep_on", "boolean", "If true, also turn on WakeLock so the screen stays on after waking.")
                param("unlock_swipe", "boolean", "If true and screen is locked without PIN/password, swipe up to dismiss.")
            })
        tool("phone.notifications",
            "Query, inspect active status bar entries, clear, or configure notification listener capture for WeChat, Douyin, and other apps.", 15000,
            optional = {
                param("action", "string", "list (default), active, clear, or config.")
                param("package", "string", "Filter by package or alias: wechat, douyin, all.")
                param("since_id", "integer", "Return notifications with id greater than this value.")
                param("limit", "integer", "Max items to return (default 20).")
                param("mark_read", "boolean", "Update unread cursor when listing (default true).")
                param("push_enabled", "boolean", "For action=config: enable or disable proactive chat pushes.")
                param("watch_packages", "string", "For action=config: comma-separated package names to watch.")
                param("session_id", "string", "For action=config: optional UUID chat session for proactive pushes.")
            })
        tool("phone.input_state",
            "Inspect the current input box before typing or sending: returns text, is_empty, length, source (a11y, ime, ocr, none).", 20000,
            optional = {
                param("x", "number", "Optional input field x in dp to tap first.")
                param("y", "number", "Optional input field y in dp to tap first.")
                param("label", "string", "Optional input field label to tap first.")
                param("index", "integer", "0-based match index when using label.")
                param("ocr_fallback", "boolean", "Use bottom-bar text recognition if tree and IME are empty (default true).")
            })
        tool("phone.clear_input",
            "Clear all draft text from the focused input field (works via accessibility node or blind IME connection in WeChat).", 20000,
            optional = {
                param("x", "number", "Optional input field x in dp to tap first.")
                param("y", "number", "Optional input field y in dp to tap first.")
                param("label", "string", "Optional input field label to tap first.")
                param("index", "integer", "0-based match index when using label.")
            })
        tool("phone.send_message",
            "Safely send a chat message: optionally focuses field, checks and clears old draft, enters text, taps send/Enter, and verifies delivery.", 60000,
            required = { param("text", "string", "Exact message text to send.") },
            optional = {
                param("input_x", "number", "Optional input box x in dp.")
                param("input_y", "number", "Optional input box y in dp.")
                param("input_label", "string", "Optional input box label.")
                param("send_x", "number", "Optional send button x in dp.")
                param("send_y", "number", "Optional send button y in dp.")
                param("send_label", "string", "Optional send button label.")
                param("clear_before", "boolean", "Clear any existing draft before typing (default true).")
                param("verify", "boolean", "Verify input emptied and message appeared in chat (default true).")
                param("method", "string", "Typing method: auto (default), set_text, paste, or ime.")
            })
        tool("phone.lock",
            "Exclusive command lock so scheduled patrols and manual operations do not collide. Pass lock_token on mutating calls while held.", 35000,
            optional = {
                param("action", "string", "status (default), acquire, renew, or release.")
                param("owner", "string", "Caller label when acquiring (e.g. manual, patrol).")
                param("token", "string", "Lock token for renew or release.")
                param("ttl_s", "integer", "Lock timeout in seconds (5..180, default 30).")
                param("wait_s", "integer", "Seconds to wait when busy (0..30, default 0).")
                param("force", "boolean", "Preempt or release another owner's lock (default false).")
            })
        tool("phone.ocr",
            "Run bundled offline Chinese+Latin text recognition on the screen (or a crop region) and fuse with recent app notifications.", 25000,
            optional = {
                param("crop", "string", "Optional crop region in dp as x,y,w,h.")
            })
        tool("phone.save_image",
            "Save an image directly into the phone gallery (Pictures/MuseDive or chosen album). Supports single base64, chunked transfer, or URL.", 45000,
            optional = {
                param("data_base64", "string", "Base64-encoded image bytes (or chunk bytes for chunked transfer).")
                param("url", "string", "HTTP(S) URL for the phone to download and save directly.")
                param("filename", "string", "Target filename (e.g. avatar.jpg).")
                param("mime_type", "string", "MIME type (default image/jpeg).")
                param("album", "string", "Album subfolder under Pictures (default MuseDive).")
                param("transfer_id", "string", "Unique ID when sending a large image in multiple chunks.")
                param("chunk_index", "integer", "0-based chunk index for chunked transfer.")
                param("total_chunks", "integer", "Total chunk count for chunked transfer.")
            })
        tool("phone.upload_media",
            "List recent photos in the phone gallery or upload one to gadget-data/<filename> on the Muse VM.", 45000,
            optional = {
                param("action", "string", "list (default) or upload.")
                param("limit", "integer", "Number of recent photos to list (default 15, max 50).")
                param("id", "string", "Gallery item id from action=list when action=upload.")
                param("filename", "string", "Optional destination filename inside gadget-data/.")
            })
        tool("phone.clipboard",
            "Read or write the phone clipboard text.", 15000,
            optional = {
                param("action", "string", "read (default) or write.")
                param("text", "string", "Text to copy when action=write.")
                param("sensitive", "boolean", "Mark clipboard content sensitive on Android 13+ (default false).")
            })
        tool("phone.open_page",
            "Jump directly to a specific app page, deep link URI, Activity, or a recent chat notification (WeChat group / Douyin DM).", 30000,
            optional = {
                param("chat", "string", "Jump directly to the latest notification matching this group/sender name.")
                param("notification_id", "integer", "Jump directly using a notif_id from phone.notifications.")
                param("uri", "string", "Deep link URI (ACTION_VIEW).")
                param("package", "string", "Target package name.")
                param("activity", "string", "Target activity class name.")
                param("action", "string", "Intent action name.")
                param("extras", "object", "Optional key-value extras map.")
            })
        tool("phone.logs",
            "Read or clear the persistent on-device operation log (timestamps, commands, tap coordinates, typed text summaries, errors).", 15000,
            optional = {
                param("action", "string", "list (default) or clear.")
                param("limit", "integer", "Max entries to return (default 50).")
                param("command", "string", "Substring filter on command name.")
                param("only_errors", "boolean", "Return only failed operations (default false).")
            })
    }

    private fun JsonObjectBuilder.tool(
        name: String,
        description: String,
        timeoutMs: Int,
        required: JsonObjectBuilder.() -> Unit = {},
        optional: JsonObjectBuilder.() -> Unit = {},
    ) {
        put(name, buildJsonObject {
            put("description", JsonPrimitive(description))
            put("required", buildJsonObject(required))
            put("optional", buildJsonObject(optional))
            put("timeout_ms", JsonPrimitive(timeoutMs))
        })
    }

    private fun JsonObjectBuilder.param(name: String, type: String, description: String) {
        put(name, buildJsonObject {
            put("type", JsonPrimitive(type))
            put("description", JsonPrimitive(description))
        })
    }
}
