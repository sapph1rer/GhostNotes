package app.ghostnotes

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.Executors
import uniffi.ghostnotes_ffi.decodeQr
import uniffi.ghostnotes_ffi.qrJoin

/** Full-screen camera that collects every code of a share, then hands back the sealed file. */
@Composable
fun ScanDialog(onDismiss: () -> Unit, onData: (ByteArray) -> Unit) = Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var status by remember { mutableStateOf(tr("Point the camera at the QR code.")) }
    // Touched on the main thread only.
    val seen = remember { mutableSetOf<String>() }
    var done by remember { mutableStateOf(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.CAMERA) }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { ProcessCameraProvider.getInstance(ctx).get().unbindAll() }
            executor.shutdown()
        }
    }

    fun onCode(text: String) {
        if (done || !seen.add(text)) return
        runCatching { qrJoin(seen.toList()) }.onSuccess { p ->
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            val data = p.data
            if (data != null) {
                done = true
                onData(data)
            } else status = tr("%d of %d codes scanned", p.have, p.total)
        }.onFailure {
            seen.remove(text)
            status = tr("This QR code isn't from GhostNotes, or belongs to another share.")
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
                val view = PreviewView(c).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
                val future = ProcessCameraProvider.getInstance(c)
                future.addListener({
                    if (executor.isShutdown) return@addListener
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    // The default 640x480 is too coarse for dense codes.
                    val resolution = ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(android.util.Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                        .build()
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(resolution)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    // Decoded in Rust from the Y plane: no ML Kit / Play Services.
                    analysis.setAnalyzer(executor) { img ->
                        img.use {
                            val plane = it.planes[0]
                            val bytes = ByteArray(plane.buffer.remaining()).also { b -> plane.buffer.get(b) }
                            val text = decodeQr(it.width.toUInt(), it.height.toUInt(), plane.rowStride.toUInt(), bytes)
                            if (text != null) ContextCompat.getMainExecutor(c).execute { onCode(text) }
                        }
                    }
                    future.get().run {
                        unbindAll()
                        bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    }
                }, ContextCompat.getMainExecutor(c))
                view
            })
            Viewfinder()
        } else {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(tr("Camera access is needed to scan QR codes. Pictures are never saved."), color = Color.White, textAlign = TextAlign.Center)
                Button({ permission.launch(Manifest.permission.CAMERA) }) { Text(tr("Allow camera")) }
            }
        }
        Row(Modifier.statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onDismiss) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("Back"), tint = Color.White) }
            Text(tr("Scan QR code"), color = Color.White, style = MaterialTheme.typography.titleLarge)
        }
        if (granted) Surface(
            shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.6f),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 48.dp),
        ) {
            Text(status, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = Color.White, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun Viewfinder() = Canvas(Modifier.fillMaxSize().graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
    val side = size.minDimension * 0.72f
    val topLeft = Offset((size.width - side) / 2, (size.height - side) / 2)
    val radius = CornerRadius(28.dp.toPx())
    drawRect(Color.Black.copy(alpha = 0.55f))
    drawRoundRect(Color.Transparent, topLeft, Size(side, side), radius, blendMode = BlendMode.Clear)
    drawRoundRect(Color.White, topLeft, Size(side, side), radius, style = Stroke(3.dp.toPx()))
}
