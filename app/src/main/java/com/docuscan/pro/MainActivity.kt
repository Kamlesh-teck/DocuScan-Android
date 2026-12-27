package com.docuscan.pro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val ZOOMS = listOf(0.5f, 0.75f, 1f, 1.5f, 2f, 3f)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            ) {
                Surface(Modifier.fillMaxSize()) { DocuScanScreen() }
            }
        }
    }
}

private fun newCameraUri(ctx: Context): Uri {
    val dir = File(ctx.cacheDir, "shots").apply { mkdirs() }
    val f = File(dir, "shot_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
}

// Full-resolution decode, capped at 3600 px like the HTML version; EXIF rotation is applied by ImageDecoder
private suspend fun loadPage(ctx: Context, uri: Uri): EditPage = withContext(Dispatchers.IO) {
    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val s = info.size
        val k = min(1f, 3600f / max(s.width, s.height))
        if (k < 1f) dec.setTargetSize((s.width * k).roundToInt(), (s.height * k).roundToInt())
    }
    EditPage(bmp)
}

private fun fname(s: String): String =
    s.trim().ifEmpty { "Scan" }.replace(Regex("""[\\/:*?"<>|]"""), "-")

@Composable
fun DocuScanScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val pages = remember { mutableStateListOf<EditPage>() }
    var cur by remember { mutableIntStateOf(0) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    var name by remember { mutableStateOf("Scan") }
    var opt by remember { mutableStateOf(PdfOptions()) }
    val page = pages.getOrNull(cur)

    fun setPage(f: (EditPage) -> EditPage) {
        if (cur in pages.indices) pages[cur] = f(pages[cur])
    }
    fun addPages(list: List<EditPage>) {
        pages.addAll(list)
        cur = pages.size - 1
    }
    fun zoomBy(d: Int) {
        val i = ZOOMS.indexOf(zoom).let { if (it < 0) 2 else it }
        zoom = ZOOMS[(i + d).coerceIn(0, ZOOMS.lastIndex)]
    }
    fun task(label: String, block: suspend () -> String) = scope.launch {
        busy = label
        val msg = try { block() } catch (e: Exception) { "Error: ${e.message ?: "unknown"}" }
        busy = null
        snack.showSnackbar(msg)
    }
    fun exportJpg(all: Boolean) {
        val snap = if (all) pages.toList() else listOfNotNull(page)
        if (snap.isEmpty()) return
        val f = fname(name)
        val q = opt.quality
        task("Saving JPG…") {
            var n = 0
            snap.forEachIndexed { i, p ->
                val bytes = withContext(Dispatchers.Default) { jpegBytes(renderPage(p, 3000), q) }
                val file = if (snap.size > 1) "$f-${i + 1}.jpg" else "$f.jpg"
                withContext(Dispatchers.IO) { saveToDownloads(ctx, file, "image/jpeg", bytes) }
                n++
            }
            "$n JPG saved to Downloads"
        }
    }

    // Camera: full-resolution photo through the system camera app
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = camUri
        if (ok && uri != null) task("Adding photo…") {
            addPages(listOf(loadPage(ctx, uri)))
            "Page added"
        }
    }
    // Gallery: one or more images
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) task("Importing…") {
            val list = uris.map { loadPage(ctx, it) }
            addPages(list)
            "${list.size} page(s) added"
        }
    }

    // Preview: re-render when the page or zoom level changes. A short delay skips the
    // intermediate values of a fast slider drag, so the work is not queued up.
    LaunchedEffect(page, zoom > 1f) {
        if (page == null) { preview = null; return@LaunchedEffect }
        delay(60)
        preview = withContext(Dispatchers.Default) { renderPage(page, if (zoom > 1f) 1600 else 1000) }
    }

    Scaffold(snackbarHost = { SnackbarHost(snack) }) { pad ->
        Column(
            Modifier
                .padding(pad)
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("DocuScan Pro", style = MaterialTheme.typography.headlineMedium)

            busy?.let {
                Column {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val u = newCameraUri(ctx)
                    camUri = u
                    takePhoto.launch(u)
                }) { Text("Take photo") }
                OutlinedButton(onClick = {
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text("Upload images") }
            }
            Text(
                "Camera access is only used by the camera app you open. Images never leave your device.",
                style = MaterialTheme.typography.bodySmall
            )

            if (page == null) {
                Text("No pages yet. Take a photo or upload images to start.")
            } else {
                // Preview with zoom
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(onClick = { zoomBy(-1) }) { Text("−") }
                            Text(
                                if (zoom == 1f) "Fit" else "${(zoom * 100).roundToInt()}%",
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                            OutlinedButton(onClick = { zoomBy(1) }) { Text("+") }
                            TextButton(onClick = { zoom = 1f }) { Text("Fit") }
                        }
                        BoxWithConstraints(
                            Modifier
                                .fillMaxWidth()
                                .height(440.dp)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            val fitW = maxWidth
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState()),
                                contentAlignment = Alignment.Center
                            ) {
                                preview?.let {
                                    Image(
                                        bitmap = it.asImageBitmap(),
                                        contentDescription = "Page preview",
                                        contentScale = ContentScale.FillWidth,
                                        modifier = Modifier.width(if (zoom == 1f) fitW else fitW * zoom)
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { if (cur > 0) cur-- }) { Text("‹") }
                            Text(
                                "Page ${cur + 1} / ${pages.size}",
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Center
                            )
                            TextButton(onClick = { if (cur < pages.lastIndex) cur++ }) { Text("›") }
                        }
                    }
                }

                // Edit
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Edit page", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { setPage { it.copy(rot = (it.rot + 270) % 360) } }) { Text("Rotate L") }
                            OutlinedButton(onClick = { setPage { it.copy(rot = (it.rot + 90) % 360) } }) { Text("Rotate R") }
                            OutlinedButton(onClick = {
                                pages.removeAt(cur)
                                cur = max(0, cur - 1)
                            }) { Text("Delete") }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                Filter.ORIG to "Original",
                                Filter.ENH to "Colour enhance",
                                Filter.E2 to "Soft enhance",
                                Filter.GRAY to "Grayscale",
                                Filter.BW to "Black & white"
                            ).forEach { (f, label) ->
                                FilterChip(
                                    selected = page.filter == f,
                                    onClick = { setPage { it.copy(filter = f) } },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Text("Brightness ${page.bright}")
                        Slider(
                            value = page.bright.toFloat(),
                            onValueChange = { v -> setPage { it.copy(bright = v.roundToInt()) } },
                            valueRange = 50f..150f
                        )
                        Text("Contrast ${page.contrast}")
                        Slider(
                            value = page.contrast.toFloat(),
                            onValueChange = { v -> setPage { it.copy(contrast = v.roundToInt()) } },
                            valueRange = 50f..200f
                        )
                    }
                }

                // Export
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Export", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("File name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = !opt.letter, onClick = { opt = opt.copy(letter = false) }, label = { Text("A4") })
                            FilterChip(selected = opt.letter, onClick = { opt = opt.copy(letter = true) }, label = { Text("Letter") })
                            FilterChip(selected = !opt.landscape, onClick = { opt = opt.copy(landscape = false) }, label = { Text("Portrait") })
                            FilterChip(selected = opt.landscape, onClick = { opt = opt.copy(landscape = true) }, label = { Text("Landscape") })
                        }
                        Text("Margin ${opt.marginMm.roundToInt()} mm")
                        Slider(
                            value = opt.marginMm,
                            onValueChange = { opt = opt.copy(marginMm = it) },
                            valueRange = 0f..30f
                        )
                        Text("Quality ${opt.quality}")
                        Slider(
                            value = opt.quality.toFloat(),
                            onValueChange = { opt = opt.copy(quality = it.roundToInt()) },
                            valueRange = 30f..100f
                        )
                        OutlinedTextField(
                            value = opt.watermark,
                            onValueChange = { opt = opt.copy(watermark = it) },
                            label = { Text("Watermark text") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = opt.header,
                            onValueChange = { opt = opt.copy(header = it) },
                            label = { Text("Header text") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = opt.password,
                            onValueChange = { opt = opt.copy(password = it) },
                            label = { Text("Password (optional)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "A PDF password only deters casual opening. It is not strong encryption.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = opt.pageNumbers, onCheckedChange = { opt = opt.copy(pageNumbers = it) })
                            Text("Page numbers")
                            Spacer(Modifier.width(12.dp))
                            Checkbox(checked = opt.date, onCheckedChange = { opt = opt.copy(date = it) })
                            Text("Add date")
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val snap = pages.toList()
                                val o = opt
                                val f = fname(name)
                                task("Building PDF…") {
                                    val bytes = withContext(Dispatchers.Default) {
                                        buildPdf(snap.map { renderPage(it, 3000) }, o)
                                    }
                                    val uri = withContext(Dispatchers.IO) {
                                        saveToDownloads(ctx, "$f.pdf", "application/pdf", bytes)
                                    }
                                    if (uri != null) "PDF saved to Downloads" else "Could not save the file"
                                }
                            }) { Text("Download PDF") }
                            OutlinedButton(onClick = { exportJpg(false) }) { Text("Download JPG") }
                            OutlinedButton(onClick = { exportJpg(true) }) { Text("Download all JPG") }
                        }
                        TextButton(onClick = {
                            pages.clear()
                            cur = 0
                        }) { Text("Clear all pages") }
                    }
                }
            }
        }
    }
}
