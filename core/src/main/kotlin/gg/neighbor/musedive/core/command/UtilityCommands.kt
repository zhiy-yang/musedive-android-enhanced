// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.command

import gg.neighbor.musedive.core.command.ActionResults.Companion.fail
import gg.neighbor.musedive.core.link.LinkResult
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** `phone.clipboard`, `phone.open_page`, `phone.save_image`, `phone.upload_media` (requirements #11 & #12). */
internal class UtilityCommands(
    private val phone: PhoneActions,
    private val clock: Clock,
    private val results: ActionResults,
    private val owner: () -> OwnerPolicy,
    private val uploadNamed: suspend (path: String, bytes: ByteArray, mimeType: String) -> String?,
) {
    private val transferBuffer = FileTransferBuffer(clock)

    suspend fun clipboard(p: Params): JsonObject {
        val action = p.string("action")?.lowercase()?.ifEmpty { null } ?: "read"
        return when (action) {
            "read" -> {
                val res = phone.clipboardRead() ?: return fail("could not read clipboard")
                LinkResult.ok(JsonObject(mapOf(
                    "text" to JsonPrimitive(res.text),
                    "has_text" to JsonPrimitive(res.hasText),
                    "source" to JsonPrimitive(res.source),
                )))
            }
            "write" -> {
                val text = p.string("text") ?: return fail("phone.clipboard write requires text")
                val sensitive = p.flag("sensitive") == true
                if (!phone.clipboardWrite(text, sensitive)) return fail("could not write clipboard")
                LinkResult.ok(JsonObject(mapOf(
                    "written" to JsonPrimitive(true),
                    "length" to JsonPrimitive(text.length),
                )))
            }
            else -> fail("unknown clipboard action: $action (use read, write)")
        }
    }

    suspend fun openPage(raw: JsonObject, p: Params): JsonObject {
        val pkg = p.string("package")?.trim()?.ifEmpty { null }
        if (pkg != null && pkg in owner().blockedPackages) return fail(ActionCommands.BLOCKED)
        val extrasMap = LinkedHashMap<String, String>()
        (raw["extras"] as? JsonObject)?.forEach { (k, v) ->
            val str = (v as? JsonPrimitive)?.content ?: v.toString()
            extrasMap[k] = str
        }
        val req = OpenPageRequest(
            uri = p.string("uri")?.trim()?.ifEmpty { null },
            packageName = pkg,
            activity = p.string("activity")?.trim()?.ifEmpty { null },
            action = p.string("action")?.trim()?.ifEmpty { null },
            extras = extrasMap,
            chat = p.string("chat")?.trim()?.ifEmpty { null },
            notificationId = p.number("notification_id")?.toLong(),
        )
        if (req.uri == null && req.packageName == null && req.action == null && req.chat == null && req.notificationId == null) {
            return fail("phone.open_page requires uri, package, action, chat, or notification_id")
        }
        val before = results.signature()
        val start = clock.nowMs()
        val res = phone.openPage(req)
        if (!res.ok) return fail("open_page failed: ${res.detail}")
        val fields = buildMap {
            put("detail", JsonPrimitive(res.detail))
            res.target?.let { put("target", JsonPrimitive(it)) }
        }
        return results.finish(start, before, fields)
    }

    suspend fun saveImage(p: Params): JsonObject {
        val album = p.string("album")?.trim()?.ifEmpty { null }
        val mime = p.string("mime_type")?.trim()?.ifEmpty { null } ?: "image/jpeg"
        val filename = p.string("filename")?.trim()?.ifEmpty { null }
            ?: "muse_${System.currentTimeMillis()}.${if (mime.contains("png")) "png" else if (mime.contains("webp")) "webp" else "jpg"}"

        val url = p.string("url")?.trim()?.ifEmpty { null }
        if (url != null) {
            val downloaded = phone.downloadUrl(url) ?: return fail("failed to download image from url")
            val saved = phone.saveMedia(downloaded.first, filename, downloaded.second.ifEmpty { mime }, album)
            return saveResponse(saved)
        }

        val b64 = p.string("data_base64") ?: return fail("phone.save_image requires data_base64 or url")
        val chunkBytes = try {
            Base64.getDecoder().decode(b64)
        } catch (e: IllegalArgumentException) {
            return fail("invalid base64 data")
        }
        val transferId = p.string("transfer_id")?.trim()?.ifEmpty { null }
        val totalChunks = p.int("total_chunks")
        if (transferId != null && totalChunks != null && totalChunks > 1) {
            val chunkIndex = p.int("chunk_index") ?: return fail("chunk_index is required for chunked transfer")
            return when (val r = transferBuffer.putChunk(transferId, chunkIndex, totalChunks, chunkBytes, filename, mime)) {
                is FileTransferBuffer.Result.Incomplete -> LinkResult.ok(JsonObject(mapOf(
                    "complete" to JsonPrimitive(false),
                    "transfer_id" to JsonPrimitive(transferId),
                    "received" to JsonPrimitive(r.received),
                    "total" to JsonPrimitive(r.total),
                )))
                is FileTransferBuffer.Result.Error -> fail(r.message)
                is FileTransferBuffer.Result.Complete -> saveResponse(phone.saveMedia(r.bytes, r.filename, r.mimeType, album))
            }
        }
        return saveResponse(phone.saveMedia(chunkBytes, filename, mime, album))
    }

    suspend fun uploadMedia(p: Params): JsonObject {
        val action = p.string("action")?.lowercase()?.ifEmpty { null } ?: "list"
        if (action == "list") {
            val limit = (p.int("limit") ?: 15).coerceIn(1, 50)
            val items = phone.listGallery(limit)
            return LinkResult.ok(JsonObject(mapOf(
                "items" to JsonArray(items.map { it.toJson() }),
                "count" to JsonPrimitive(items.size),
            )))
        }
        if (action != "upload") return fail("unknown upload_media action: $action (use list, upload)")
        val id = p.string("id")?.trim()?.ifEmpty { null } ?: return fail("phone.upload_media upload requires id")
        val file = phone.readGalleryFile(id) ?: return fail("gallery item not found or unreadable: $id")
        val safeName = p.string("filename")?.trim()?.ifEmpty { null } ?: file.second
        val targetPath = "gadget-data/$safeName"
        val uploaded = uploadNamed(targetPath, file.first, file.third)
            ?: return fail("failed to upload $safeName to Muse VM")
        return LinkResult.ok(JsonObject(mapOf(
            "uploaded" to JsonPrimitive(true),
            "vm_path" to JsonPrimitive(uploaded),
            "filename" to JsonPrimitive(safeName),
            "mime_type" to JsonPrimitive(file.third),
            "bytes_size" to JsonPrimitive(file.first.size),
        )))
    }

    private fun saveResponse(res: SavedMediaResult): JsonObject {
        if (!res.ok) return fail(res.error ?: "failed to save image to gallery")
        return LinkResult.ok(JsonObject(buildMap {
            put("complete", JsonPrimitive(true))
            put("saved", JsonPrimitive(true))
            put("bytes_size", JsonPrimitive(res.bytesSize))
            res.uri?.let { put("uri", JsonPrimitive(it)) }
            res.path?.let { put("path", JsonPrimitive(it)) }
        }))
    }
}
