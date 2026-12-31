// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.util

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import gg.neighbor.musedive.core.command.GalleryItem
import gg.neighbor.musedive.core.command.SavedMediaResult
import gg.neighbor.musedive.link.MuseClient
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/** Saves images into the phone gallery and lists/reads recent gallery images for transfer. */
object MediaTransfer {
    suspend fun saveToGallery(
        context: Context,
        bytes: ByteArray,
        filename: String,
        mimeType: String,
        album: String?,
    ): SavedMediaResult = withContext(Dispatchers.IO) {
        val safeName = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifEmpty { "muse_${System.currentTimeMillis()}.jpg" }
        val safeAlbum = (album?.replace(Regex("[^a-zA-Z0-9._-]"), "_")?.ifEmpty { null }) ?: "MuseDive"
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safeName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$safeAlbum")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext SavedMediaResult(false, error = "MediaStore insert returned null")
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ?: return@withContext SavedMediaResult(false, error = "cannot open MediaStore output stream")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                SavedMediaResult(true, uri = uri.toString(), path = "Pictures/$safeAlbum/$safeName", bytesSize = bytes.size)
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), safeAlbum)
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, safeName)
                file.writeBytes(bytes)
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(mimeType), null)
                SavedMediaResult(true, uri = "file://${file.absolutePath}", path = file.absolutePath, bytesSize = bytes.size)
            }
        }.getOrElse { e ->
            SavedMediaResult(false, error = e.message ?: "save failed")
        }
    }

    suspend fun downloadUrl(url: String): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return@withContext null
        runCatching {
            val req = Request.Builder().url(url).build()
            MuseClient.okHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body.bytes()
                if (body.size > 20 * 1024 * 1024) return@withContext null
                val mime = resp.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                body to mime
            }
        }.getOrNull()
    }

    suspend fun listGallery(context: Context, limit: Int): List<GalleryItem> = withContext(Dispatchers.IO) {
        val out = ArrayList<GalleryItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_ADDED,
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                while (cursor.moveToNext() && out.size < limit) {
                    out += GalleryItem(
                        id = cursor.getLong(idCol).toString(),
                        displayName = cursor.getString(nameCol) ?: "image.jpg",
                        mimeType = cursor.getString(mimeCol) ?: "image/jpeg",
                        sizeBytes = cursor.getLong(sizeCol),
                        dateAddedSec = cursor.getLong(dateCol),
                    )
                }
            }
        }
        out
    }

    suspend fun readGalleryItem(context: Context, idStr: String): Triple<ByteArray, String, String>? = withContext(Dispatchers.IO) {
        val id = idStr.toLongOrNull() ?: return@withContext null
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        runCatching {
            var name = "image_$id.jpg"
            var mime = "image/jpeg"
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0) ?: name
                    mime = c.getString(1) ?: mime
                }
            }
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@withContext null
            if (bytes.size > 20 * 1024 * 1024) return@withContext null
            Triple(bytes, name, mime)
        }.getOrNull()
    }
}
