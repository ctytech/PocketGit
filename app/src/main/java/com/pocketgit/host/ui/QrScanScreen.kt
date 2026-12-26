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
import androidx.compose.foundation.background
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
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
fun QrScanScreen(onScanned: (url: String, token: String, cert: String?) -> Unit, onCancel: () -> Unit) {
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

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            Row(
                Modifier.fillMaxWidth().background(Paper).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCancel) { Text("← BACK", color = Ink, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                Spacer(Modifier.weight(1f))
                Text("SCAN PAIRING CODE", style = MaterialTheme.typography.labelMedium, color = Ink)
            }
        },
    ) { padding ->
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
                            val decoded = decodeQr(luminance)
                            if (decoded != null) {
                                // Only lock out further scans once this QR is
                                // actually a valid pairing payload. Setting
                                // the flag for an unrelated QR used to make
                                // the scanner ignore every later code.
                                parsePairingDetails(decoded)?.let { details ->
                                    if (scanned.compareAndSet(false, true)) {
                                        // Analyzer thread -> post navigation to main.
                                        Handler(Looper.getMainLooper()).post { onScanned(details.url, details.token, details.cert) }
                                    }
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

@Serializable
data class PairingPayload(
    val type: String = "pocketgit-pair",
    val url: String,
    val token: String,
    // SHA-256 of the primary's HTTPS certificate; the replica pins it. Absent over HTTP.
    val cert: String? = null,
)

/** What one pairing QR code says. */
data class PairingDetails(val url: String, val token: String, val cert: String?)

// Built once: a Json instance is expensive to create, and a scan calls this per frame group.
private val PairingJson = Json { encodeDefaults = true }
private val LenientJson = Json { ignoreUnknownKeys = true }
private val SHA256_HEX = Regex("[0-9a-f]{64}")

/** Builds the exact JSON payload encoded in the pairing QR code. */
fun pairingPayload(url: String, token: String, cert: String? = null): String =
    PairingJson.encodeToString(PairingPayload(url = url, token = token, cert = cert))

fun parsePairing(text: String): Pair<String, String>? = parsePairingDetails(text)?.let { it.url to it.token }

/** Reads a pairing QR code. The certificate fingerprint is optional: codes from HTTP primaries carry none. */
fun parsePairingDetails(text: String): PairingDetails? = runCatching {
    val json = LenientJson.parseToJsonElement(text.trim()).jsonObject
    val type = json["type"]?.jsonPrimitive?.contentOrNull
    val url = json["url"]?.jsonPrimitive?.contentOrNull?.trim()?.trimEnd('/')
    val token = json["token"]?.jsonPrimitive?.contentOrNull?.trim()
    // Only a well-formed digest is pinned; anything else would lock the replica out.
    val cert = json["cert"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        ?.takeIf { SHA256_HEX.matches(it) }
    if (type == "pocketgit-pair" && !url.isNullOrBlank() && !token.isNullOrBlank() &&
        (url.startsWith("http://") || url.startsWith("https://"))
    ) PairingDetails(url, token, cert) else null
}.getOrNull()

/** Decode a QR code from a camera luminance source (pure ZXing, unit-testable). */
internal fun decodeQr(luminance: LuminanceSource): String? = runCatching {
    MultiFormatReader().apply {
        setHints(
            EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
                put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE))
            }
        )
    }.decode(BinaryBitmap(HybridBinarizer(luminance))).text
}.getOrNull()

/** Decode a tightly packed 8-bit luminance image (used by tests and camera analysis). */
internal fun decodeQrLuminance(data: ByteArray, width: Int, height: Int): String? =
    decodeQr(PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false))

private fun ImageProxy.toLuminanceSource(): PlanarYUVLuminanceSource? {
    val plane = planes.firstOrNull() ?: return null
    if (plane.pixelStride != 1) return null
    val buffer = plane.buffer
    // The Y plane's rows can be padded (rowStride > width). Copy row by row
    // so ZXing sees a tightly-packed width x height image instead of
    // sheared rows (which made QR detection fail on some cameras).
    val rowStride = plane.rowStride
    if (rowStride < width) return null
    val data = ByteArray(width * height)
    val start = buffer.position()
    for (row in 0 until height) {
        if (start + row * rowStride + width > buffer.limit()) return null
        buffer.position(start + row * rowStride)
        buffer.get(data, row * width, width)
    }
    return PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
}
