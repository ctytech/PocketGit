package com.pocketgit.host.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Scans a backup-pairing QR code produced by the primary's Backup screen.
 * Decodes {"type":"pocketgit-pair","url":...,"token":...} and returns the
 * fields via onScanned (always on the main thread, exactly once).
 * Manual URL + token entry remains available on the Backup screen.
 *
 * Robustness notes (this screen crashed on real devices before):
 *  - ProcessCameraProvider is obtained asynchronously via a listener on
 *    the main executor, never with a blocking `.get()` on the main
 *    thread, and binding failures are caught and surfaced as a message
 *    instead of crashing.
 *  - The analyzer runs on a background thread, so `onScanned` is posted
 *    back to the main thread (navigation must not run off-main).
 *  - The analyzer executor is created once and shut down on dispose.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrScanScreen(onScanned: (url: String, token: String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
        if (!it) cameraError = "Camera permission was denied. You can enter the URL and token manually on the Backup screen."
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Scan pairing QR code") }, navigationIcon = { IconButton(onClick = onCancel) { Text("←") } }) }) { padding ->
        if (!hasPermission) {
            Text(
                cameraError ?: "Requesting camera permission…",
                modifier = Modifier.padding(padding).padding(16.dp),
            )
            return@Scaffold
        }
        val previewView = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.PERFORMANCE } }
        val scanned = remember { AtomicBoolean(false) }
        val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
        DisposableEffect(lifecycleOwner) {
            // bindToLifecycle unbinds automatically when the lifecycle is
            // destroyed; only the analyzer executor needs explicit cleanup.
            onDispose { analyzerExecutor.shutdown() }
        }
        LaunchedEffect(hasPermission, previewView) {
            if (!hasPermission) return@LaunchedEffect
            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener({
                runCatching {
                    val cameraProvider = providerFuture.get()
                    val preview = Preview.Builder().build().apply { surfaceProvider = previewView.surfaceProvider }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(analyzerExecutor) { imageProxy ->
                        try {
                            val luminance = imageProxy.toLuminanceSource() ?: return@setAnalyzer
                            val result = runCatching {
                                MultiFormatReader().apply {
                                    setHints(
                                        EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
                                            put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
                                        }
                                    )
                                }.decode(BinaryBitmap(HybridBinarizer(luminance)))
                            }.getOrNull()
                            if (result != null && scanned.compareAndSet(false, true)) {
                                parsePairing(result.text)?.let { (url, token) ->
                                    // Analyzer thread -> post navigation to main.
                                    Handler(Looper.getMainLooper()).post { onScanned(url, token) }
                                }
                            }
                        } finally {
                            imageProxy.close()
                        }
                    }
                    cameraProvider.unbindAll()
                    // Prefer the back camera; fall back to the front camera
                    // (emulators often have only one) instead of failing.
                    val selector = runCatching {
                        CameraSelector.DEFAULT_BACK_CAMERA
                        cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                    }.getOrDefault(false).let {
                        if (it) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                    }
                    cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
                }.onFailure { e ->
                    cameraError = "Camera could not be started: ${e.message}. You can enter the URL and token manually on the Backup screen."
                }
            }, ContextCompat.getMainExecutor(context))
        }
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            if (cameraError != null) {
                Text(cameraError!!, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

fun parsePairing(text: String): Pair<String, String>? = runCatching {
    val json = Json { ignoreUnknownKeys = true }.parseToJsonElement(text).jsonObject
    val type = json["type"]?.jsonPrimitive?.contentOrNull
    val url = json["url"]?.jsonPrimitive?.contentOrNull
    val token = json["token"]?.jsonPrimitive?.contentOrNull
    if (type == "pocketgit-pair" && !url.isNullOrBlank() && !token.isNullOrBlank()) url to token else null
}.getOrNull()

private fun ImageProxy.toLuminanceSource(): PlanarYUVLuminanceSource? {
    val plane = planes.firstOrNull() ?: return null
    if (plane.pixelStride != 1) return null
    val buffer = plane.buffer
    val data = ByteArray(buffer.remaining())
    buffer.get(data)
    return PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
}
