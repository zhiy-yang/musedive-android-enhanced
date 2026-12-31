// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import gg.neighbor.musedive.R
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.pairing.PairingImport
import gg.neighbor.musedive.ui.theme.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch

private const val SDK_PAGE = "https://gadgets.muse.ai/settings/sdk-tokens"

@Composable
fun PairingScreen(onBack: () -> Unit) {
    var platform by rememberSaveable { mutableStateOf("") }
    var step by rememberSaveable { mutableIntStateOf(0) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun back() {
        if (busy) return
        when {
            step > 0 -> step--
            platform.isNotEmpty() -> platform = ""
            else -> onBack()
        }
    }
    BackHandler { back() }
    if (platform == "manual") {
        ManualPairing(::back)
        return
    }
    PageColumn {
        PageTop(stringResource(R.string.pair_title), ::back)
        if (platform.isEmpty()) {
            Text(stringResource(R.string.qr_choose))
            for (name in listOf("Mac", "Windows")) {
                PairKey(name, { platform = name }, fill = Signal.hero)
            }
            PairKey(stringResource(R.string.qr_other), { platform = "manual" })
            PairKey(stringResource(R.string.no_mac_title), { expanded = !expanded })
            if (expanded) Text(stringResource(R.string.no_mac_body), Modifier.padding(top = Space.l))
            return@PageColumn
        }
        SectionHeading("0${step + 1}", "$platform · ${step + 1} / 3")
        when (step) {
            0 -> {
                val suffix = if (platform == "Windows") "-windows" else ""
                Text(stringResource(R.string.qr_download, platform))
                Text("https://museearth.ai/download/muse-pair$suffix", Modifier.padding(top = Space.l))
            }
            1 -> {
                val context = LocalContext.current
                var fallback by remember { mutableStateOf(false) }
                Text(stringResource(R.string.qr_link))
                PairKey(stringResource(R.string.pair_sdk_open), {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SDK_PAGE))) }
                        .onFailure { fallback = true }
                })
                if (fallback) Text(SDK_PAGE)
            }
            2 -> ScanPairing(busy, { busy = it }, onBack)
        }
        if (step < 2) PairKey(stringResource(R.string.next), { step++ }, fill = Signal.hero)
    }
}

@Composable
private fun ScanPairing(busy: Boolean, setBusy: (Boolean) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val paired by context.museDive.pairing.paired.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    val failure = stringResource(R.string.qr_error)

    fun import(raw: String?) {
        scanning = false
        if (raw == null) {
            message = failure
            setBusy(false)
            return
        }
        scope.launch {
            try {
                val result = PairingImport.importBytes(context, raw.toByteArray(), newOnly = true)
                message = context.getString(importText(result), (result as? PairingImport.Result.Paired)?.vmName ?: "")
            } finally {
                setBusy(false)
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else {
            message = failure
            setBusy(false)
        }
    }

    Text(stringResource(R.string.qr_private))
    message?.let { Text(it) }
    if (scanning) {
        BackHandler {
            scanning = false
            setBusy(false)
        }
        QrCameraScanner(onResult = ::import)
        PairKey(stringResource(R.string.qr_cancel), {
            scanning = false
            setBusy(false)
        })
        return
    }
    if (paired && !busy) {
        if (message == null) Text(stringResource(R.string.mac_existing))
        PairKey(stringResource(R.string.next), onBack, fill = Signal.hero)
        return
    }
    PairKey(stringResource(R.string.qr_scan), {
        setBusy(true)
        message = null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            scanning = true
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }, enabled = !busy, fill = Signal.hero)
}

/**
 * In-app QR scanner (CameraX preview/analysis + ZXing decoding) so pairing
 * works on phones without Google Play services, where the GMS code scanner
 * is unavailable. Calls [onResult] once with the decoded text, or null if
 * the camera cannot be opened.
 */
@Composable
private fun QrCameraScanner(onResult: (String?) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = remember { context as? androidx.activity.ComponentActivity }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    fun finish(raw: String?) {
        if (done.compareAndSet(false, true)) {
            ContextCompat.getMainExecutor(context).execute { onResult(raw) }
        }
    }
    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val providerFuture = ProcessCameraProvider.getInstance(ctx)
            providerFuture.addListener({
                try {
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(
                            ResolutionSelector.Builder()
                                .setResolutionStrategy(
                                    ResolutionStrategy(
                                        Size(1920, 1080),
                                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                                    )
                                )
                                .build()
                        )
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(executor) { image ->
                        try {
                            if (!done.get()) decodeQr(image)?.let(::finish)
                        } finally {
                            image.close()
                        }
                    }
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner ?: throw IllegalStateException("no lifecycle owner"),
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis,
                    )
                } catch (_: Exception) {
                    finish(null)
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        },
        modifier = Modifier.fillMaxWidth().height(480.dp).padding(top = Space.l),
    )
    DisposableEffect(Unit) {
        onDispose {
            executor.shutdown()
            runCatching {
                ProcessCameraProvider.getInstance(context).get().unbindAll()
            }
        }
    }
}

private fun decodeQr(image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val rowStride = plane.rowStride
    val width = image.width
    val height = image.height
    val data = ByteArray(width * height)
    if (rowStride == width) {
        buffer.get(data, 0, minOf(data.size, buffer.remaining()))
    } else {
        val row = ByteArray(rowStride)
        for (y in 0 until height) {
            buffer.position(y * rowStride)
            buffer.get(row, 0, minOf(rowStride, buffer.remaining()))
            System.arraycopy(row, 0, data, y * width, width)
        }
    }
    // QR codes decode at any rotation, so the frame rotation needs no handling.
    val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
    val hints = mapOf(DecodeHintType.TRY_HARDER to true)
    for (bitmap in listOf(
        BinaryBitmap(HybridBinarizer(source)),
        BinaryBitmap(GlobalHistogramBinarizer(source)),
    )) {
        try {
            return QRCodeReader().decode(bitmap, hints).text
        } catch (_: Exception) {
            // Try the next binarizer; a frame without a code is normal.
        }
    }
    return null
}

@Composable
private fun PairKey(text: String, onClick: () -> Unit, fill: Color? = null, enabled: Boolean = true) {
    Key(text, onClick, Modifier.fillMaxWidth().padding(top = Space.l), fill, enabled)
}
