// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi
import gg.neighbor.musedive.core.command.CropRect
import gg.neighbor.musedive.core.command.Screenshot
import gg.neighbor.musedive.core.command.ScreenshotOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Screenshots through the accessibility service (Android 11+), supporting JPEG/WebP, crop regions,
 * and optional block-level diff-only captures to cut upload time and context usage.
 */
class Screenshotter(private val service: AccessibilityService) {
    private val executor = Executors.newSingleThreadExecutor()
    private val diffLock = Any()
    private var prevThumb: Bitmap? = null

    suspend fun jpeg(maxSide: Int, quality: Double): Screenshot =
        capture(ScreenshotOptions(maxSide = maxSide, quality = quality), 1.0f)

    suspend fun captureBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val shot = takeWithRetry()
        return if (shot is Shot.Taken) shot.bitmap else null
    }

    suspend fun capture(options: ScreenshotOptions, density: Float): Screenshot {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Screenshot.Unavailable("api_level")
        val shot = takeWithRetry()
        return when (shot) {
            is Shot.Taken -> processBitmap(shot.bitmap, options, density)
            is Shot.Failed -> Screenshot.Unavailable(reason(shot.code))
        }
    }

    private suspend fun takeWithRetry(): Shot {
        var shot = take()
        // The system allows about three screenshots a second.
        if (shot is Shot.Failed && shot.code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            delay(RETRY_MS)
            shot = take()
        }
        return shot
    }

    private fun processBitmap(full: Bitmap, options: ScreenshotOptions, density: Float): Screenshot {
        val d = density.toDouble().coerceAtLeast(0.5)
        var working: Bitmap = full
        var diffCropped = false
        var diffRatio: Double? = null
        var cropDpUsed: CropRect? = null

        try {
            // 1. Explicit crop region takes precedence.
            val reqCrop = options.cropDp
            if (reqCrop != null) {
                val left = (reqCrop.x * d).toInt().coerceIn(0, full.width - 1)
                val top = (reqCrop.y * d).toInt().coerceIn(0, full.height - 1)
                val right = ((reqCrop.x + reqCrop.w) * d).toInt().coerceIn(left + 1, full.width)
                val bottom = ((reqCrop.y + reqCrop.h) * d).toInt().coerceIn(top + 1, full.height)
                working = Bitmap.createBitmap(full, left, top, right - left, bottom - top)
                cropDpUsed = CropRect(left / d, top / d, (right - left) / d, (bottom - top) / d)
            } else if (options.diffOnly) {
                val diff = computeDiff(full)
                diffRatio = diff.ratio
                if (diff.ratio < UNCHANGED_RATIO) {
                    return Screenshot.Unchanged(diff.ratio)
                }
                val box = diff.boxPx
                val fullArea = full.width.toLong() * full.height.toLong()
                if (box != null && (box.width.toLong() * box.height.toLong()) < fullArea * 0.65) {
                    working = Bitmap.createBitmap(full, box.left, box.top, box.width, box.height)
                    diffCropped = true
                    cropDpUsed = CropRect(box.left / d, box.top / d, box.width / d, box.height / d)
                }
            } else {
                // Keep diff reference fresh on full-screen captures.
                updatePrevThumb(full)
            }

            return encode(working, options.maxSide, options.quality, options.format, diffCropped, cropDpUsed, diffRatio)
        } finally {
            if (working !== full) working.recycle()
            full.recycle()
        }
    }

    private data class PxBox(val left: Int, val top: Int, val width: Int, val height: Int)
    private data class DiffInfo(val ratio: Double, val boxPx: PxBox?)

    private fun makeThumb(full: Bitmap): Bitmap {
        val scale = minOf(1.0, DIFF_THUMB_SIDE.toDouble() / maxOf(full.width, full.height))
        val w = (full.width * scale).toInt().coerceAtLeast(16)
        val h = (full.height * scale).toInt().coerceAtLeast(16)
        return Bitmap.createScaledBitmap(full, w, h, true)
    }

    private fun updatePrevThumb(full: Bitmap) {
        val next = makeThumb(full)
        synchronized(diffLock) {
            prevThumb?.recycle()
            prevThumb = next
        }
    }

    private fun computeDiff(full: Bitmap): DiffInfo {
        val curr = makeThumb(full)
        val prev = synchronized(diffLock) {
            val old = prevThumb
            prevThumb = curr
            old
        } ?: return DiffInfo(1.0, null)

        try {
            if (prev.width != curr.width || prev.height != curr.height) {
                return DiffInfo(1.0, null)
            }
            val w = curr.width
            val h = curr.height
            val p1 = IntArray(w * h)
            val p2 = IntArray(w * h)
            prev.getPixels(p1, 0, w, 0, 0, w, h)
            curr.getPixels(p2, 0, w, 0, 0, w, h)

            var changed = 0
            var minX = w
            var minY = h
            var maxX = -1
            var maxY = -1
            val step = 2
            var sampled = 0
            var y = 0
            while (y < h) {
                var x = 0
                while (x < w) {
                    val idx = y * w + x
                    val c1 = p1[idx]
                    val c2 = p2[idx]
                    val dr = abs(Color.red(c1) - Color.red(c2))
                    val dg = abs(Color.green(c1) - Color.green(c2))
                    val db = abs(Color.blue(c1) - Color.blue(c2))
                    sampled++
                    if (dr > DIFF_THRESHOLD || dg > DIFF_THRESHOLD || db > DIFF_THRESHOLD) {
                        changed++
                        if (x < minX) minX = x
                        if (y < minY) minY = y
                        if (x > maxX) maxX = x
                        if (y > maxY) maxY = y
                    }
                    x += step
                }
                y += step
            }
            val ratio = if (sampled > 0) changed.toDouble() / sampled.toDouble() else 1.0
            if (maxX < minX || maxY < minY) return DiffInfo(ratio, null)
            val sx = full.width.toDouble() / w
            val sy = full.height.toDouble() / h
            val pad = 16
            val left = (minX * sx - pad).toInt().coerceIn(0, full.width - 1)
            val top = (minY * sy - pad).toInt().coerceIn(0, full.height - 1)
            val right = ((maxX + step) * sx + pad).toInt().coerceIn(left + 1, full.width)
            val bottom = ((maxY + step) * sy + pad).toInt().coerceIn(top + 1, full.height)
            return DiffInfo(ratio, PxBox(left, top, right - left, bottom - top))
        } finally {
            prev.recycle()
        }
    }

    private sealed class Shot {
        class Taken(val bitmap: Bitmap) : Shot()
        class Failed(val code: Int) : Shot()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun take(): Shot = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val buffer = result.hardwareBuffer
                val hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                val software = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                hardware?.recycle()
                buffer.close()
                if (cont.isActive) cont.resume(if (software != null) Shot.Taken(software) else Shot.Failed(-1))
            }

            override fun onFailure(errorCode: Int) {
                if (cont.isActive) cont.resume(Shot.Failed(errorCode))
            }
        })
    }

    private fun encode(
        bitmap: Bitmap,
        maxSide: Int,
        quality: Double,
        format: String,
        diffCropped: Boolean,
        cropDp: CropRect?,
        diffRatio: Double?,
    ): Screenshot {
        val scale = minOf(1.0, maxSide.toDouble() / maxOf(bitmap.width, bitmap.height))
        val scaled = if (scale < 1.0) {
            Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        } else {
            bitmap
        }
        val useWebp = format.equals("webp", ignoreCase = true)
        val compressFmt = if (useWebp) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
            else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        } else {
            Bitmap.CompressFormat.JPEG
        }
        val out = ByteArrayOutputStream()
        scaled.compress(compressFmt, (quality * 100).toInt().coerceIn(1, 100), out)
        val result = Screenshot.Jpeg(
            bytes = out.toByteArray(),
            width = scaled.width,
            height = scaled.height,
            format = if (useWebp) "webp" else "jpeg",
            diffCropped = diffCropped,
            cropDp = cropDp,
            diffRatio = diffRatio,
        )
        if (scaled !== bitmap) scaled.recycle()
        return result
    }

    private fun reason(code: Int): String = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "rate_limited"
        SECURE_WINDOW -> "secure_window"
        else -> "failed"
    }

    private companion object {
        const val RETRY_MS = 400L
        const val SECURE_WINDOW = 6
        const val DIFF_THUMB_SIDE = 320
        const val DIFF_THRESHOLD = 18
        const val UNCHANGED_RATIO = 0.002
    }
}
