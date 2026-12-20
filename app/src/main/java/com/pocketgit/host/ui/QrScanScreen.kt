package com.pocketgit.host.ui

import android.Manifest
import android.content.pm.PackageManager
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

/**
 * Scans a backup-pairing QR code produced by the primary's Backup screen.
 * Decodes {"type":"pocketgit-pair","url":...,"token":...} and returns the
 * fields via onScanned. Manual URL + token entry remains available.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrScanScreen(onScanned: (url: String, token: String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Scan pairing QR code") }, navigationIcon = { IconButton(onClick = onCancel) { Text("←") } }) }) { padding ->
        if (!hasPermission) {
            Text("Camera permission is required to scan. You can enter the URL and token manually on the Backup screen.", modifier = Modifier.padding(padding).padding(16.dp))
            return@Scaffold
        }
        val previewView = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.PERFORMANCE } }
        LaunchedEffect(hasPermission) {
            val cameraProvider = ProcessCameraProvider.getInstance(context).get()
            val preview = Preview.Builder().build().apply { surfaceProvider = previewView.surfaceProvider }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(Executors.newSingleThreadExecutor()) { imageProxy ->
                try {
                    val luminance = imageProxy.toLuminanceSource() ?: return@setAnalyzer
                    val result = runCatching {
                        MultiFormatReader().apply {
                            setHints(EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply { put(DecodeHintType.POSSIBLE_FORMATS, listOf(BarcodeFormat.QR_CODE)) })
                        }.decode(BinaryBitmap(HybridBinarizer(luminance)))
                    }.getOrNull()
                    if (result != null) {
                        parsePairing(result.text)?.let { (url, token) -> onScanned(url, token) }
                    }
                } finally {
                    imageProxy.close()
                }
            }
            runCatching {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
        }
        AndroidView(factory = { previewView }, modifier = Modifier.padding(padding).fillMaxSize())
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
