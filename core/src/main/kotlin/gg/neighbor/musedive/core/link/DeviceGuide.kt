// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

/** The Markdown `device.guide` answer: how Muse sees and operates this phone. */
object DeviceGuide {
    val text: String = """
        # MuseDive Android Controller

        This gadget is the MuseDive app (MuseDive for Android) running directly on the user's Android phone. It reads the screen through Android's accessibility service (plus bundled offline Chinese+Latin recognition when an app hides its tree), receives WeChat/Douyin notifications proactively, and operates any app directly.

        ## How to operate any app (Observe -> Act -> Verify)

        1. **Observe:** `phone.tap`, `phone.key`, `phone.swipe`, `phone.back`, `phone.open`, `phone.home`, `phone.type`, `phone.send_message` and `phone.run` return the screen `texts` after waiting for the screen to settle, plus `settled` and, when known, `screen_changed`. For a fresh read use `phone.screen` with `include_image=false, upload=false`.
        2. **Compact / diff screenshots:** Pass `compact=true`, `format="webp"`, `max_side=480`, `quality=0.45`, `crop="x,y,w,h"`, or `diff_only=true` to `phone.screen` / `camera.capture` for much faster, smaller captures.
        3. **Open an app or jump directly:** Call `phone.open` for an app, or `phone.open_page(chat="群名")` / `phone.open_page(notification_id=...)` to jump straight into a recent WeChat group or Douyin DM.
        4. **Safe messaging (no draft collision):**
           - Check the input box first with `phone.input_state`, or clear it with `phone.clear_input` (both support blind IME mode in WeChat).
           - Prefer `phone.send_message(text=..., clear_before=true, verify=true)` to clear any leftover draft, type, send, and verify delivery in one call.
        5. **WeChat & apps with hidden trees:** Use `phone.ocr` (or `phone.screen` with `ocr="auto"`/`"always"`) to read screen text fused with the latest notifications for that app.
        6. **Notifications & status:**
           - Incoming WeChat/Douyin messages are pushed proactively to chat with sender, group, preview, and `notif_id`. Use `phone.notifications` to list, inspect active status bar entries, clear, or reconfigure.
           - Call `device.health` (or read `gadget-data/android-status.json` uploaded on heartbeat) for battery, charging, foreground app, screen on/off, lockscreen, WakeLock, VPN, and reconnect count.
        7. **Keep awake & wake remotely:** Use `phone.wakelock(enabled=true/false, mode="dim"|"bright")` and `phone.wake(keep_on=..., unlock_swipe=...)`.
        8. **Command lock:** Call `phone.lock(action="acquire", owner="manual", force=true)` before multi-step flows and pass `lock_token` on mutating calls; release when done.
        9. **Files, clipboard, logs:** Use `phone.save_image` (base64, chunked, or URL) to push images to the phone gallery, `phone.upload_media` to pull gallery photos to `gadget-data/`, `phone.clipboard` to read/write clipboard, and `phone.logs` to inspect the on-device operation log.

        ## Notes
        - Coordinates are dp (density-independent pixels) with origin `(0, 0)` at the top-left of the whole screen, status bar included (typically about `411 x 914`).
        - Text entries may carry `editable`, `focused`, `checked`, `selected`, `hint` and `password` (never read).
        - The phone must be unlocked for app interaction; MuseDive cannot bypass a secure lock screen.
        - Commands need MuseDive's accessibility service to be on. Call `device.health` if an action reports not ready.
    """.trimIndent()
}
