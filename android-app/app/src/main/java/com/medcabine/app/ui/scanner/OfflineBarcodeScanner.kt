package com.medcabine.app.ui.scanner

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.medcabine.app.R
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lifecycle-bound, offline barcode/QR scanner.
 *
 * The composable only reports a scanned value; workspace lookup and database writes belong to
 * the calling feature. Showing this composable is the explicit user action that triggers the
 * CAMERA runtime permission request.
 */
@Composable
fun OfflineBarcodeScanner(
    onCodeDetected: (ScannedProductCode) -> Unit,
    onManualEntryRequested: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf(false) }
    var cameraSessionKey by remember { mutableStateOf(0) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted
        permissionDenied = !granted
    }

    LaunchedEffect(Unit) {
        if (!permissionGranted) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.scanner_title),
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            text = stringResource(R.string.scanner_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        when {
            permissionGranted -> {
                key(cameraSessionKey) {
                    CameraPreview(
                        lifecycleOwner = lifecycleOwner,
                        onCodeDetected = onCodeDetected,
                        onCameraError = { cameraError = true },
                        modifier = Modifier.fillMaxWidth().height(320.dp)
                    )
                }
                if (cameraError) {
                    Text(
                        stringResource(R.string.scanner_camera_error),
                        color = MaterialTheme.colorScheme.error
                    )
                    OutlinedButton(
                        onClick = {
                            cameraError = false
                            cameraSessionKey += 1
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.scanner_retry_camera)) }
                }
                OutlinedButton(
                    onClick = onManualEntryRequested,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.scanner_manual_entry)) }
            }
            permissionDenied -> {
                Text(
                    stringResource(R.string.scanner_permission_denied),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {
                        permissionDenied = false
                        permissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.scanner_retry_permission)) }
                Button(
                    onClick = onManualEntryRequested,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.scanner_manual_entry)) }
            }
            else -> {
                Text(stringResource(R.string.scanner_permission_waiting))
                OutlinedButton(
                    onClick = onManualEntryRequested,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(stringResource(R.string.scanner_manual_entry)) }
            }
        }
    }
}

@Composable
private fun CameraPreview(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onCodeDetected: (ScannedProductCode) -> Unit,
    onCameraError: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentOnCodeDetected by rememberUpdatedState(onCodeDetected)
    val currentOnCameraError by rememberUpdatedState(onCameraError)
    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val cameraProviderFuture = remember(context) {
        ProcessCameraProvider.getInstance(context)
    }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_EAN_8,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_EAN_13,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_UPC_A,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_UPC_E,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_CODE_128,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_CODE_39,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_ITF,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_CODABAR,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_DATA_MATRIX,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_PDF417,
                com.google.mlkit.vision.barcode.common.Barcode.FORMAT_AZTEC
            )
            .build()
        BarcodeScanning.getClient(options)
    }
    val resultDelivered = remember { AtomicBoolean(false) }
    val frameProcessing = remember { AtomicBoolean(false) }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )

    DisposableEffect(lifecycleOwner, previewView, scanner, analyzerExecutor) {
        val disposed = AtomicBoolean(false)
        val mainExecutor = ContextCompat.getMainExecutor(context)

        cameraProviderFuture.addListener({
            if (disposed.get()) return@addListener
            try {
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(analyzerExecutor) { imageProxy ->
                    if (disposed.get() || resultDelivered.get() || !frameProcessing.compareAndSet(false, true)) {
                        imageProxy.close()
                        return@setAnalyzer
                    }
                    val mediaImage = imageProxy.image
                    if (mediaImage == null) {
                        frameProcessing.set(false)
                        imageProxy.close()
                    } else {
                        try {
                            val inputImage = InputImage.fromMediaImage(
                                mediaImage,
                                imageProxy.imageInfo.rotationDegrees
                            )
                            scanner.process(inputImage)
                                .addOnSuccessListener { barcodes ->
                                    if (!disposed.get() && !resultDelivered.get()) {
                                        val result = barcodes.firstNotNullOfOrNull { barcode ->
                                            val rawValue = barcode.rawValue
                                                ?.takeIf { it.isNotBlank() }
                                                ?: return@firstNotNullOfOrNull null
                                            if (!resultDelivered.compareAndSet(false, true)) {
                                                return@firstNotNullOfOrNull null
                                            }
                                            ScannedProductCode(
                                                value = rawValue,
                                                format = BarcodeFormatMapper.toProductCodeFormat(barcode.format)
                                            )
                                        }
                                        if (result != null) currentOnCodeDetected(result)
                                    }
                                }
                                .addOnFailureListener {
                                    // A single unreadable frame is recoverable; keep analyzing later frames.
                                }
                                .addOnCompleteListener {
                                    frameProcessing.set(false)
                                    imageProxy.close()
                                }
                        } catch (_: Exception) {
                            frameProcessing.set(false)
                            imageProxy.close()
                            if (!disposed.get()) currentOnCameraError()
                        }
                    }
                }

                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
            } catch (_: Exception) {
                if (!disposed.get()) currentOnCameraError()
            }
        }, mainExecutor)

        onDispose {
            disposed.set(true)
            cameraProviderFuture.addListener({
                runCatching { cameraProviderFuture.get().unbindAll() }
            }, mainExecutor)
            scanner.close()
            analyzerExecutor.shutdown()
        }
    }
}
