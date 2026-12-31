// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ocr

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import gg.neighbor.musedive.core.command.OcrResult
import gg.neighbor.musedive.core.command.ScreenItem
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Bundled offline Chinese+Latin text recognition via ML Kit (no Google Play services required).
 */
object OcrEngine {
    @Volatile private var client: TextRecognizer? = null

    private fun recognizer(): TextRecognizer = client ?: synchronized(this) {
        client ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()).also { client = it }
    }

    suspend fun recognize(
        bitmap: Bitmap,
        density: Float,
        offsetXdp: Double = 0.0,
        offsetYdp: Double = 0.0,
        fullWidthDp: Double = bitmap.width / density.toDouble(),
        fullHeightDp: Double = bitmap.height / density.toDouble(),
    ): OcrResult {
        val start = SystemClock.uptimeMillis()
        val image = InputImage.fromBitmap(bitmap, 0)
        val result: Text = suspendCancellableCoroutine { cont ->
            recognizer().process(image)
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
        }
        val d = density.toDouble().coerceAtLeast(0.5)
        val items = mutableListOf<ScreenItem>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val txt = line.text.trim()
                val box = line.boundingBox ?: continue
                if (txt.isEmpty()) continue
                items += ScreenItem(
                    text = txt,
                    left = offsetXdp + box.left / d,
                    top = offsetYdp + box.top / d,
                    right = offsetXdp + box.right / d,
                    bottom = offsetYdp + box.bottom / d,
                )
            }
        }
        items.sortWith(compareBy({ (it.top / 16.0).toInt() }, { it.left }))

        val header = items.filter { it.centerY in 24.0..115.0 }.joinToString(" ") { it.text }.trim()
        val inputArea = items.filter { it.centerY >= fullHeightDp - 110.0 }.joinToString(" ") { it.text }.trim()
        val messages = items.filter { it.centerY > 115.0 && it.centerY < fullHeightDp - 110.0 }.map { it.text }

        return OcrResult(
            items = items,
            headerGuess = header,
            messagesGuess = messages,
            inputAreaGuess = inputArea,
            widthDp = fullWidthDp,
            heightDp = fullHeightDp,
            durationMs = SystemClock.uptimeMillis() - start,
        )
    }
}
