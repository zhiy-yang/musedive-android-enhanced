// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.LinkResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

/** `phone.input_state`, `phone.clear_input` and `phone.send_message` (requirements #7 & #8). */
internal class InputCommands(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val results: ActionResults,
    private val actions: ActionCommands,
    private val typing: TypeCommand,
) {
    suspend fun inputState(p: Params): JsonObject {
        maybeTapField(p, "x", "y", "label")?.let { return it }
        val state = readCurrentState(ocrFallback = p.flag("ocr_fallback") != false)
        return LinkResult.ok(JsonObject(state.toJsonMap()))
    }

    suspend fun clearInput(p: Params): JsonObject {
        maybeTapField(p, "x", "y", "label")?.let { return it }
        val before = results.signature()
        val start = clock.nowMs()
        val res = doClear()
        val fields = linkedMapOf<String, JsonElement>(
            "cleared" to JsonPrimitive(res.cleared),
            "before_text" to JsonPrimitive(res.beforeText),
            "after_text" to JsonPrimitive(res.afterText),
            "method" to JsonPrimitive(res.method),
        )
        return results.finish(
            start, before, fields,
            error = if (res.cleared) null else "could not clear input field (${res.method})",
        )
    }

    suspend fun sendMessage(p: Params): JsonObject {
        val text = p.string("text")?.takeIf { it.isNotEmpty() }
            ?: return fail("phone.send_message requires non-empty text")
        val before = results.signature()
        val start = clock.nowMs()
        val fields = linkedMapOf<String, JsonElement>()

        // 1. Optional focus tap on input box.
        val inputX = p.number("input_x")
        val inputY = p.number("input_y")
        val inputLabel = p.string("input_label")?.trim()?.ifEmpty { null }
        if (inputLabel != null || (inputX != null && inputY != null)) {
            val tapParams = buildJsonObject {
                if (inputLabel != null) put("label", JsonPrimitive(inputLabel))
                else {
                    put("x", JsonPrimitive(inputX!!))
                    put("y", JsonPrimitive(inputY!!))
                }
            }
            val tapped = actions.tap(Params(tapParams), focus = true)
            if (!ActionCommands.isOk(tapped)) return tapped
        }

        // 2. Check existing draft and optionally clear it.
        val beforeState = readCurrentState(ocrFallback = false)
        val hadDraft = !beforeState.isEmpty
        fields["had_draft_before"] = JsonPrimitive(hadDraft)
        if (hadDraft && !beforeState.password) {
            fields["previous_draft"] = JsonPrimitive(beforeState.text)
        }
        val shouldClear = p.flag("clear_before") != false
        if (shouldClear && (hadDraft || beforeState.source == "none")) {
            val cleared = doClear()
            fields["cleared_before"] = JsonPrimitive(cleared.cleared)
            fields["clear_method"] = JsonPrimitive(cleared.method)
        }

        // 3. Enter message text without pressing enter yet.
        val typeParams = buildJsonObject {
            put("text", JsonPrimitive(text))
            put("enter", JsonPrimitive(false))
            put("clear", JsonPrimitive(false))
            p.string("method")?.let { put("method", JsonPrimitive(it)) }
        }
        val typed = typing.run(Params(typeParams))
        if (!ActionCommands.isOk(typed)) {
            return LinkResult.error("send_message failed during text entry", JsonObject(fields + ("type_result" to typed)))
        }
        fields["typed_ok"] = JsonPrimitive(true)
        (typed["payload"] as? JsonObject)?.get("blind")?.let { fields["blind_input"] = it }

        // 4. Tap explicit send button, else press Enter, else locate "发送"/"Send" label.
        val sendX = p.number("send_x")
        val sendY = p.number("send_y")
        val sendLabel = p.string("send_label")?.trim()?.ifEmpty { null }
        var sendVia: String? = null
        if (sendLabel != null || (sendX != null && sendY != null)) {
            val sp = buildJsonObject {
                if (sendLabel != null) put("label", JsonPrimitive(sendLabel))
                else {
                    put("x", JsonPrimitive(sendX!!))
                    put("y", JsonPrimitive(sendY!!))
                }
            }
            val tapped = actions.tap(Params(sp), focus = true)
            if (ActionCommands.isOk(tapped)) sendVia = if (sendLabel != null) "send_label" else "send_xy"
        }
        if (sendVia == null) {
            val focused = phone.focusedField()
            if (focused != null && phone.enter(focused) != null) {
                sendVia = "ime_enter"
            }
        }
        if (sendVia == null) {
            val snap = results.readable()
            val candidate = snap?.items?.firstOrNull { it.text.trim() in SEND_LABELS }
            if (candidate != null) {
                val via = phone.tap(candidate.centerX, candidate.centerY, TapKind.Single, candidate)
                if (via != null) sendVia = "auto_label_${candidate.text.trim()}"
            }
        }
        if (sendVia == null) {
            val ocr = phone.ocrScreen()
            val hit = ocr?.items?.firstOrNull { it.text.trim() in SEND_LABELS }
            if (hit != null && phone.tap(hit.centerX, hit.centerY, TapKind.Single, null) != null) {
                sendVia = "ocr_label_${hit.text.trim()}"
            }
        }
        fields["send_via"] = JsonPrimitive(sendVia ?: "none")
        if (sendVia == null) {
            return results.finish(start, before, fields, error = "message typed, but no send button or Enter action succeeded")
        }

        // 5. Verify delivery (if requested, default true).
        val verify = p.flag("verify") != false
        val endResult = results.finish(start, before, fields)
        if (!verify) return endResult

        val payload = LinkedHashMap<String, JsonElement>((endResult["payload"] as? JsonObject).orEmpty())
        val afterState = readCurrentState(ocrFallback = false)
        val inputEmptyAfter = afterState.isEmpty
        val screenChanged = payload["screen_changed"]?.jsonPrimitive?.content == "true"
        val needle = text.trim().take(12)
        val snapTextHit = needle.isNotEmpty() && results.readable()?.items.orEmpty().any { it.text.contains(needle) }
        var foundInChat = snapTextHit
        if (!foundInChat && needle.isNotEmpty()) {
            val ocr = phone.ocrScreen()
            if (ocr != null) {
                val height = ocr.heightDp
                foundInChat = ocr.items.any { it.bottom < height - 95.0 && it.text.contains(needle) }
                payload["ocr_checked"] = JsonPrimitive(true)
            }
        }
        val sentVerified = inputEmptyAfter && (foundInChat || screenChanged)
        val confidence = when {
            inputEmptyAfter && foundInChat -> "high"
            inputEmptyAfter && screenChanged -> "medium"
            foundInChat -> "medium"
            else -> "low"
        }
        payload["input_empty_after"] = JsonPrimitive(inputEmptyAfter)
        payload["found_in_chat"] = JsonPrimitive(foundInChat)
        payload["sent_verified"] = JsonPrimitive(sentVerified)
        payload["confidence"] = JsonPrimitive(confidence)
        return LinkResult.ok(JsonObject(payload))
    }

    private suspend fun maybeTapField(p: Params, xKey: String, yKey: String, labelKey: String): JsonObject? {
        val label = p.string(labelKey)?.trim()?.ifEmpty { null }
        val x = p.number(xKey)
        val y = p.number(yKey)
        if (label == null && x == null && y == null) return null
        val tp = buildJsonObject {
            if (label != null) put("label", JsonPrimitive(label))
            else {
                if (x == null || y == null) return fail("both $xKey and $yKey are required to tap first")
                put("x", JsonPrimitive(x))
                put("y", JsonPrimitive(y))
            }
            p.int("index")?.let { put("index", JsonPrimitive(it)) }
        }
        val res = actions.tap(Params(tp), focus = true)
        return if (ActionCommands.isOk(res)) null else res
    }

    private suspend fun readCurrentState(ocrFallback: Boolean): InputFieldState {
        val pkg = phone.activePackage()
        val snap = results.readable()
        val kb = snap?.keyboardVisible == true
        val field = phone.focusedField()
        if (field != null) {
            return InputFieldState(
                source = "a11y",
                text = if (field.password) "" else field.text,
                isEmpty = field.text.isEmpty(),
                length = field.text.length,
                selectionStart = field.selectionStart,
                selectionEnd = field.selectionEnd,
                password = field.password,
                focused = true,
                keyboardVisible = kb,
                activePackage = pkg,
            )
        }
        phone.imeInputState()?.let { return it }
        val editable = snap?.items?.firstOrNull { it.editable && !it.hint }
        if (editable != null) {
            return InputFieldState(
                source = "a11y_node",
                text = if (editable.password) "" else editable.text,
                isEmpty = editable.text.isEmpty(),
                length = editable.text.length,
                password = editable.password,
                focused = editable.focused,
                keyboardVisible = kb,
                activePackage = pkg,
            )
        }
        if (ocrFallback) {
            val size = phone.displaySizeDp()
            val crop = CropRect(40.0, (size.y - 120.0).coerceAtLeast(0.0), (size.x - 120.0).coerceAtLeast(100.0), 110.0)
            val ocr = phone.ocrScreen(crop)
            if (ocr != null) {
                val txt = ocr.items.joinToString(" ") { it.text }.trim()
                val looksHint = txt in HINT_PLACEHOLDERS
                return InputFieldState(
                    source = "ocr",
                    text = if (looksHint) "" else txt,
                    isEmpty = txt.isEmpty() || looksHint,
                    length = if (looksHint) 0 else txt.length,
                    hint = if (looksHint) txt else "",
                    keyboardVisible = kb,
                    activePackage = pkg,
                )
            }
        }
        return InputFieldState(source = "none", text = "", isEmpty = true, length = 0, keyboardVisible = kb, activePackage = pkg)
    }

    private suspend fun doClear(): ClearInputResult {
        val field = phone.focusedField()
        if (field != null) {
            val before = if (field.password) "" else field.text
            if (phone.setText(field, "", 0)) {
                clock.sleep(100L)
                val after = phone.reread(field)?.text.orEmpty()
                if (after.isEmpty()) return ClearInputResult(true, before, "", "set_text")
            }
            if (phone.key(KeyAction.Edit(EditOp.SELECT_ALL), field) != null &&
                phone.key(KeyAction.Backspace, field) != null
            ) {
                clock.sleep(100L)
                val after = phone.reread(field)?.text.orEmpty()
                return ClearInputResult(after.isEmpty(), before, after, "select_all_backspace")
            }
            return ClearInputResult(false, before, phone.reread(field)?.text ?: before, "set_text_failed")
        }
        phone.imeClearBlind()?.let { return it }
        return ClearInputResult(false, "", "", "no_input_connection")
    }

    companion object {
        private val SEND_LABELS = setOf("发送", "Send", "SEND", "传给", "确定")
        private val HINT_PLACEHOLDERS = setOf("发送消息", "发消息...", "发消息", "输入消息", "Type a message", "Message")
    }
}
