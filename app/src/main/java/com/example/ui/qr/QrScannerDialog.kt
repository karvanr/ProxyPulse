package com.example.ui.qr

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.core.qr.QrCodeCodec
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun QrScannerDialog(
    onDismiss: () -> Unit,
    onQrDetected: (String) -> Unit,
    onPickImageInstead: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .testTag("qr_scanner_dialog"),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.qr_scanner_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val hasFlash = boundCamera?.cameraInfo?.hasFlashUnit() == true
                        if (hasCameraPermission && hasFlash) {
                            IconButton(
                                onClick = {
                                    val next = !torchEnabled
                                    torchEnabled = next
                                    boundCamera?.cameraControl?.enableTorch(next)
                                },
                                modifier = Modifier.testTag("qr_scanner_torch_button")
                            ) {
                                Icon(
                                    imageVector = if (torchEnabled) {
                                        Icons.Rounded.FlashlightOn
                                    } else {
                                        Icons.Rounded.FlashlightOff
                                    },
                                    contentDescription = stringResource(R.string.qr_scanner_torch_cd)
                                )
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.common_close)
                            )
                        }
                    }
                }

                if (hasCameraPermission && !cameraError) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.Black),
                        contentAlignment = Alignment.Center
                    ) {
                        val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
                        val decodedOnce = remember { AtomicBoolean(false) }
                        val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

                        DisposableEffect(lifecycleOwner) {
                            onDispose {
                                boundCamera = null
                                analyzerExecutor.shutdown()
                            }
                        }

                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { viewCtx ->
                                val previewView = PreviewView(viewCtx)
                                val cameraProviderFuture = ProcessCameraProvider.getInstance(viewCtx)
                                cameraProviderFuture.addListener(
                                    {
                                        runCatching {
                                            val provider = cameraProviderFuture.get()
                                            val preview = Preview.Builder().build().apply {
                                                surfaceProvider = previewView.surfaceProvider
                                            }
                                            val analysis = ImageAnalysis.Builder()
                                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                                .build()
                                                .apply {
                                                    setAnalyzer(analyzerExecutor) { imageProxy ->
                                                        try {
                                                            if (decodedOnce.get()) return@setAnalyzer
                                                            val yPlane = imageProxy.planes.firstOrNull()
                                                                ?: return@setAnalyzer
                                                            val buffer = yPlane.buffer
                                                            val data = ByteArray(buffer.remaining())
                                                            buffer.get(data)
                                                            val decoded = QrCodeCodec.decodeQrFromYuvPlanes(
                                                                yBytes = data,
                                                                width = imageProxy.width,
                                                                height = imageProxy.height,
                                                                rowStride = yPlane.rowStride
                                                            )
                                                            if (!decoded.isNullOrBlank() &&
                                                                decodedOnce.compareAndSet(false, true)
                                                            ) {
                                                                mainExecutor.execute {
                                                                    onQrDetected(decoded)
                                                                }
                                                            }
                                                        } finally {
                                                            imageProxy.close()
                                                        }
                                                    }
                                                }
                                            provider.unbindAll()
                                            val cam = provider.bindToLifecycle(
                                                lifecycleOwner,
                                                CameraSelector.DEFAULT_BACK_CAMERA,
                                                preview,
                                                analysis
                                            )
                                            boundCamera = cam
                                        }.onFailure {
                                            cameraError = true
                                        }
                                    },
                                    mainExecutor
                                )
                                previewView
                            }
                        )

                        // Framing viewfinder overlay
                        val frameColor = MaterialTheme.colorScheme.primary
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val boxSize = size.minDimension * 0.66f
                            val left = (size.width - boxSize) / 2f
                            val top = (size.height - boxSize) / 2f
                            drawRoundRect(
                                color = frameColor,
                                topLeft = Offset(left, top),
                                size = Size(boxSize, boxSize),
                                cornerRadius = CornerRadius(24f, 24f),
                                style = Stroke(width = 6f)
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.qr_scanner_instruction),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = if (cameraError) {
                                stringResource(R.string.qr_scanner_error_camera)
                            } else {
                                stringResource(R.string.qr_scanner_permission_title)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = stringResource(R.string.qr_scanner_permission_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        if (!hasCameraPermission) {
                            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                                Text(stringResource(R.string.qr_scanner_grant_permission))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                OutlinedButton(
                    onClick = onPickImageInstead,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("qr_scanner_pick_image_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.sources_import_qr_image_button))
                }
            }
        }
    }
}
