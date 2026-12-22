package app.roadlink.ui.screens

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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.roadlink.R
import app.roadlink.core.channel.ChannelInvite
import app.roadlink.ui.components.PrimaryButton
import app.roadlink.ui.components.SecondaryButton
import app.roadlink.ui.theme.Space
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors

@Composable
fun QrScanScreen(onFound: (ChannelInvite) -> Unit, onEnterCode: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var failed by remember { mutableStateOf(!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) }
    var wrong by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted && !failed) ask.launch(Manifest.permission.CAMERA) }

    Box(Modifier.fillMaxSize()) {
        when {
            failed -> Message(R.string.qr_no_camera) { PrimaryButton(stringResource(R.string.devices_enter_code), onClick = onEnterCode) }
            !granted -> Message(R.string.qr_permission) {
                PrimaryButton(stringResource(R.string.action_allow)) { ask.launch(Manifest.permission.CAMERA) }
                SecondaryButton(stringResource(R.string.devices_enter_code), onClick = onEnterCode)
            }
            else -> Camera(onText = { text ->
                val invite = ChannelInvite.parse(text)
                if (invite != null) onFound(invite) else wrong = true
                invite != null
            }, onFailed = { failed = true })
        }
        Surface(Modifier.align(Alignment.TopStart).padding(Space.m), shape = MaterialTheme.shapes.medium) {
            IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.action_back)) }
        }
        if (granted && !failed) {
            Surface(Modifier.align(Alignment.BottomCenter).padding(Space.xl), shape = MaterialTheme.shapes.medium) {
                Text(
                    stringResource(if (wrong) R.string.qr_wrong else R.string.qr_hint), Modifier.padding(Space.l),
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Message(text: Int, buttons: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().padding(Space.xl),
    verticalArrangement = Arrangement.spacedBy(Space.l, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Text(stringResource(text), Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    buttons()
}

/** [onText] returns true once the code was accepted, which ends scanning. */
@Composable
private fun Camera(onText: (String) -> Boolean, onFailed: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val deliver by rememberUpdatedState(onText)
    val fail by rememberUpdatedState(onFailed)
    val view = remember { PreviewView(context) }
    DisposableEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        var done = false
        future.addListener({
            if (done) return@addListener
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))) }
                analysis.setAnalyzer(executor) { image ->
                    val text = image.use { decode(reader, it) }
                    if (text != null) main.execute { if (!done && deliver(text)) done = true }
                }
                val camera = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                provider.unbindAll()
                provider.bindToLifecycle(owner, camera, preview, analysis)
            } catch (_: Exception) {
                // CameraX reports a missing or busy camera through several exception types.
                fail()
            }
        }, main)
        onDispose {
            done = true
            if (future.isDone) runCatching { future.get().unbindAll() }
            executor.shutdown()
        }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

private fun decode(reader: MultiFormatReader, image: ImageProxy): String? {
    val plane = image.planes[0]
    val data = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
    val source = PlanarYUVLuminanceSource(data, plane.rowStride, data.size / plane.rowStride, 0, 0, minOf(image.width, plane.rowStride), minOf(image.height, data.size / plane.rowStride), false)
    return try {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: ReaderException) {
        null
    } finally {
        reader.reset()
    }
}
