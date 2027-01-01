package dev.awgproxy.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.*
import java.util.concurrent.Executors

@Composable
fun QrIcon() {
    val ink = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val u = size.width / 22
        for ((x,y) in listOf(2 to 2,14 to 2,2 to 14)) {
            drawRect(ink, Offset(x*u,y*u), Size(6*u,6*u), style = Stroke(1.7f*u))
            drawRect(ink, Offset((x+2)*u,(y+2)*u), Size(2*u,2*u))
        }
        for ((x,y) in listOf(13 to 13,18 to 13,15 to 16,18 to 18,13 to 19)) {
            drawRect(ink, Offset(x*u,y*u), Size(2.4f*u,2.4f*u))
        }
    }
}

internal fun decodeQr(source: LuminanceSource): String? {
    val reader = QRCodeReader()
    for (input in listOf(source, source.invert())) {
        try {
            return reader.decode(BinaryBitmap(HybridBinarizer(input)),
                mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8")).text
        } catch (_: ReaderException) { /* Try the opposite polarity. */ }
    }
    return null
}

private fun readImage(context: Context, uri: Uri): String? {
    require(uri.scheme == "content")
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    require(options.outWidth > 0 && options.outHeight > 0)
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2048) {
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    }
    options.inJustDecodeBounds = false
    val image = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: return null
    try {
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        return decodeQr(RGBLuminanceSource(image.width, image.height, pixels))
    } finally { image.recycle() }
}

private fun decodeFrame(frame: ImageProxy): String? {
    val plane = frame.planes[0]
    val bytes = ByteArray(plane.buffer.remaining())
    plane.buffer.get(bytes)
    return decodeQr(PlanarYUVLuminanceSource(bytes, plane.rowStride, frame.height,
        0, 0, frame.width, frame.height, false))
}

@Composable
fun QrScanner(back: () -> Unit, accept: (String) -> Unit) {
    val activity = LocalContext.current as ComponentActivity
    val scope = rememberCoroutineScope()
    var camera by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    fun result(text: String?) {
        camera = false
        if (text == null) message = "QR-код не найден. Попробуйте другое изображение."
        else if (!text.contains("[Interface]", true) || !text.contains("[Peer]", true)) {
            message = "Нужен QR-код с текстом конфигурации WireGuard или AmneziaWG."
        } else accept(text)
    }
    val request = rememberLauncherForActivityResult(RequestPermission()) { allowed ->
        camera = allowed
        if (!allowed) message = "Нет доступа к камере. Разрешите его в Android или выберите изображение."
    }
    val gallery = rememberLauncherForActivityResult(GetContent()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            val text = withContext(Dispatchers.IO) { runCatching { readImage(activity, uri) }.getOrNull() }
            loading = false
            result(text)
        }
    }
    fun start() {
        message = null
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) camera = true
        else request.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { start() }
    DisposableEffect(activity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    Column(Modifier.fillMaxSize().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
            Text("Импорт по QR-коду", style = MaterialTheme.typography.titleLarge)
        }
        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(24.dp)).background(Color.Black),
            contentAlignment = Alignment.Center) {
            if (camera) {
                val controller = remember { LifecycleCameraController(activity) }
                AndroidView(factory = { PreviewView(it).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    this.controller = controller
                } }, modifier = Modifier.fillMaxSize())
                DisposableEffect(controller) {
                    var attached = true
                    val executor = Executors.newSingleThreadExecutor()
                    val main = ContextCompat.getMainExecutor(activity)
                    fun failed() {
                        if (attached) {
                            camera = false
                            message = "Камера недоступна. Выберите изображение."
                        }
                    }
                    try {
                        controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
                        controller.setImageAnalysisAnalyzer(executor) { frame ->
                            val text = try { runCatching { decodeFrame(frame) }.getOrNull() }
                                finally { frame.close() }
                            if (text != null) main.execute { if (attached && camera) result(text) }
                        }
                        controller.bindToLifecycle(activity)
                        val init = controller.initializationFuture
                        init.addListener({ if (runCatching { init.get() }.isFailure) failed() }, main)
                    } catch (_: Exception) { failed() }
                    onDispose {
                        attached = false
                        controller.clearImageAnalysisAnalyzer()
                        controller.unbind()
                        executor.shutdown()
                    }
                }
            } else if (loading) CircularProgressIndicator()
            else OutlinedButton(onClick = { start() }) { Text("Включить камеру") }
        }
        Text(message ?: "Наведите камеру на QR-код с конфигурацией WG или AWG.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { camera = false; message = null; gallery.launch("image/*") },
            enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text("Выбрать изображение") }
    }
}
