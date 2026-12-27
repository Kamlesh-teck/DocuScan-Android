package com.docuscan.pro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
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
import java.io.ByteArrayOutputStream

private val ZOOMS = listOf(0.5f, 0.75f, 1f, 1.5f, 2f, 3f)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val ctx = LocalContext.current
            val settings = remember { AppSettings(ctx) }
            val dark = when (settings.theme) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            MaterialTheme(
                colorScheme = if (dark) darkColorScheme() else lightColorScheme()
            ) {
                Surface(Modifier.fillMaxSize()) { DocuScanApp(settings) }
            }
        }
    }
}

class ScanState(initOpt: PdfOptions) {
    val pages = mutableStateListOf<EditPage>()
    var cur by mutableIntStateOf(0)
    var zoom by mutableFloatStateOf(1f)
    var name by mutableStateOf("Scan")
    var opt by mutableStateOf(initOpt)
    var crop by mutableStateOf<Quad?>(null)   // non-null while the crop screen is open
    var camUri: Uri? = null
    val page: EditPage? get() = pages.getOrNull(cur)

    fun update(f: (EditPage) -> EditPage) {
        val p = page ?: return
        pages[cur] = f(p)
    }

    fun zoomBy(d: Int) {
        val i = ZOOMS.indexOf(zoom).let { if (it < 0) 2 else it }
        zoom = ZOOMS[(i + d).coerceIn(0, ZOOMS.lastIndex)]
    }
}

private fun newCameraUri(ctx: Context): Uri {
    val dir = File(ctx.cacheDir, "shots").apply { mkdirs() }
    val f = File(dir, "shot_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
}

// Full-resolution decode, capped at 3600 px. EXIF rotation is applied by ImageDecoder.
private suspend fun loadPage(ctx: Context, uri: Uri): EditPage = withContext(Dispatchers.IO) {
    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { dec, info, _ ->
        dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val k = min(1f, 2800f / max(info.size.width, info.size.height))
        if (k < 1f) dec.setTargetSize((info.size.width * k).roundToInt(), (info.size.height * k).roundToInt())
    }
    EditPage(bmp)
}

private fun fname(s: String): String =
    s.trim().ifEmpty { "Scan" }.replace(Regex("""[\\/:*?"<>|]"""), "-")

@Composable
private fun DocuScanApp(settings: AppSettings) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val lib = remember { Library(ctx) }
    val s = remember { ScanState(PdfOptions(letter = settings.letter, quality = settings.quality)) }
    var tab by rememberSaveable { mutableStateOf(0) }          // 0 Scan, 1 Library, 2 Text, 3 Settings
    var busy by remember { mutableStateOf<String?>(null) }
    var libVer by remember { mutableStateOf(0) }
    var ocrText by rememberSaveable { mutableStateOf("") }
    var ocrLang by rememberSaveable { mutableStateOf(OcrLang.LATIN) }

    fun task(label: String, block: suspend () -> String?) {
        scope.launch {
            busy = label
            val msg = try { block() } catch (e: Exception) { "Error: ${e.message ?: "unknown"}" }
            busy = null
            if (msg != null) snack.showSnackbar(msg)
        }
    }

    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = s.camUri
        if (ok && uri != null) task("Adding photo…") {
            s.pages.add(loadPage(ctx, uri))
            s.cur = s.pages.size - 1
            "Page added"
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) task("Importing…") {
            val list = uris.map { loadPage(ctx, it) }
            s.pages.addAll(list)
            s.cur = s.pages.size - 1
            "${list.size} page(s) added"
        }
    }

    fun exportPdf() {
        val snap = s.pages.toList()
        if (snap.isEmpty()) return
        val o = s.opt
        val f = fname(s.name)
        task("Building PDF…") {
            val bytes = withContext(Dispatchers.Default) { buildPdf(snap.map { renderPage(it, 2800) }, o) }
            val uri = withContext(Dispatchers.IO) { saveToDownloads(ctx, "$f.pdf", "application/pdf", bytes) }
            if (settings.autoSave) {
                val jpgs = withContext(Dispatchers.Default) { snap.map { jpegBytes(renderPage(it, 2800), o.quality) } }
                withContext(Dispatchers.IO) { lib.save(f, jpgs) }
                libVer++
            }
            if (uri != null) "PDF saved to Downloads" else "Could not save the file"
        }
    }

    fun exportImg(all: Boolean, png: Boolean) {
        val snap = if (all) s.pages.toList() else listOfNotNull(s.page)
        if (snap.isEmpty()) return
        val f = fname(s.name)
        val q = s.opt.quality
        val ext = if (png) "png" else "jpg"
        val mime = if (png) "image/png" else "image/jpeg"
        task("Saving $ext…") {
            snap.forEachIndexed { i, p ->
                val bytes = withContext(Dispatchers.Default) {
                    val bmp = renderPage(p, 2800)
                    ByteArrayOutputStream().also {
                        bmp.compress(
                            if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                            if (png) 100 else q,
                            it
                        )
                    }.toByteArray()
                }
                val file = if (snap.size > 1) "$f-${i + 1}.$ext" else "$f.$ext"
                withContext(Dispatchers.IO) { saveToDownloads(ctx, file, mime, bytes) }
            }
            "${snap.size} $ext saved to Downloads"
        }
    }

    fun saveLib() {
        val snap = s.pages.toList()
        if (snap.isEmpty()) return
        val q = s.opt.quality
        val nm = fname(s.name)
        task("Saving to library…") {
            val jpgs = withContext(Dispatchers.Default) { snap.map { jpegBytes(renderPage(it, 2800), q) } }
            withContext(Dispatchers.IO) { lib.save(nm, jpgs) }
            libVer++
            "Saved to library"
        }
    }

    fun openDoc(d: Doc) {
        task("Opening…") {
            val list = withContext(Dispatchers.IO) {
                (0 until d.count).map { EditPage(BitmapFactory.decodeFile(lib.pageFile(d, it).path)) }
            }
            s.pages.addAll(list)
            s.cur = s.pages.size - 1
            s.name = d.name
            tab = 0
            "Pages added"
        }
    }

    fun pdfDoc(d: Doc) {
        task("Building PDF…") {
            val bytes = withContext(Dispatchers.Default) {
                buildPdf((0 until d.count).map { BitmapFactory.decodeFile(lib.pageFile(d, it).path) }, PdfOptions())
            }
            val uri = withContext(Dispatchers.IO) {
                saveToDownloads(ctx, fname(d.name) + ".pdf", "application/pdf", bytes)
            }
            if (uri != null) "PDF saved to Downloads" else "Could not save the file"
        }
    }

    fun autoCrop() {
        val pg = s.page ?: return
        task("Finding page…") {
            val q = withContext(Dispatchers.Default) { detectQuad(pg.source) }
            if (q != null) {
                s.crop = q
                "Page mil gaya. Corners adjust karo, phir Apply karo."
            } else {
                s.crop = defaultQuad()
                "Page edge clear nahi mila. 4 corners khud drag karo."
            }
        }
    }

    fun applyCrop(q: Quad) {
        val pg = s.page ?: return
        val idx = s.cur
        task("Straightening…") {
            val full = isFullQuad(q)
            val warp = if (full) null else withContext(Dispatchers.Default) { warpQuad(pg.source, q) }
            s.pages[idx] = pg.copy(quad = if (full) null else q, warp = warp)
            s.crop = null
            "Crop applied"
        }
    }

    fun runOcr(all: Boolean) {
        val snap = if (all) s.pages.toList() else listOfNotNull(s.page)
        if (snap.isEmpty()) return
        val lang = ocrLang
        task("Reading text…") {
            val out = ArrayList<String>()
            snap.forEach { p ->
                val bmp = withContext(Dispatchers.Default) {
                    renderPage(p.copy(filter = Filter.ORIG, bright = 100, contrast = 100), 2200)
                }
                out.add(recognizeText(ctx, bmp, lang).trim())
            }
            ocrText = out.joinToString("\n\n--- page break ---\n\n")
            "Text extracted"
        }
    }

    fun saveTxt() {
        val t = ocrText
        if (t.isBlank()) return
        val nm = fname(s.name)
        task("Saving TXT…") {
            val uri = withContext(Dispatchers.IO) {
                saveToDownloads(ctx, "$nm.txt", "text/plain", t.toByteArray(Charsets.UTF_8))
            }
            if (uri != null) "TXT saved to Downloads" else "Could not save the file"
        }
    }

    // Full-screen crop editor
    val cropQ = s.crop
    val pg = s.page
    if (cropQ != null && pg != null) {
        Scaffold(snackbarHost = { SnackbarHost(snack) }) { pad ->
            Box(Modifier.padding(pad)) {
                CropScreen(
                    source = pg.source,
                    quad = cropQ,
                    busy = busy,
                    onQuad = { s.crop = it },
                    onAuto = { autoCrop() },
                    onApply = { s.crop?.let { applyCrop(it) } },
                    onCancel = { s.crop = null }
                )
            }
        }
        return
    }

    val tabs = listOf("Scan" to "▢", "Library" to "☰", "Text" to "Aa", "Settings" to "⚙")

    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Text(icon, style = MaterialTheme.typography.titleMedium) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            busy?.let { label ->
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp))
            }
            when (tab) {
                0 -> ScanTab(
                    s = s,
                    onTakePhoto = {
                        val u = newCameraUri(ctx)
                        s.camUri = u
                        takePhoto.launch(u)
                    },
                    onPick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onCrop = { s.crop = s.page?.quad ?: defaultQuad() },
                    onPdf = { exportPdf() },
                    onImg = { all, png -> exportImg(all, png) },
                    onSaveLib = { saveLib() },
                    onDelete = {
                        if (s.pages.isNotEmpty()) {
                            s.pages.removeAt(s.cur)
                            s.cur = max(0, s.cur - 1)
                        }
                    },
                    onClear = {
                        s.pages.clear()
                        s.cur = 0
                        s.name = "Scan"
                    }
                )
                1 -> LibraryTab(
                    lib = lib,
                    version = libVer,
                    onOpen = { openDoc(it) },
                    onPdf = { pdfDoc(it) },
                    onFav = {
                        lib.writeMeta(it.copy(fav = !it.fav))
                        libVer++
                    },
                    onRename = { d, n ->
                        lib.writeMeta(d.copy(name = n))
                        libVer++
                    },
                    onDelete = {
                        lib.delete(it)
                        libVer++
                    }
                )
                2 -> TextTab(
                    text = ocrText,
                    onText = { ocrText = it },
                    lang = ocrLang,
                    onLang = { ocrLang = it },
                    onRead = { all -> runOcr(all) },
                    onTxt = { saveTxt() }
                )
                else -> SettingsTab(
                    settings = settings,
                    onWipe = {
                        lib.list().forEach { lib.delete(it) }
                        libVer++
                    }
                )
            }
        }
    }
}

@Composable
private fun ScanTab(
    s: ScanState,
    onTakePhoto: () -> Unit,
    onPick: () -> Unit,
    onCrop: () -> Unit,
    onPdf: () -> Unit,
    onImg: (Boolean, Boolean) -> Unit,
    onSaveLib: () -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit
) {
    val page = s.page
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    val hi = s.zoom > 1f

    // Re-render after a short pause, so a fast slider drag does not queue up heavy work
    LaunchedEffect(page, hi) {
        if (page == null) {
            preview = null
            return@LaunchedEffect
        }
        delay(60)
        preview = withContext(Dispatchers.Default) { renderPage(page, if (hi) 1400 else 800) }
    }

    Column(
        Modifier.fillMaxSize().padding(14.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onTakePhoto) { Text("Take photo") }
            OutlinedButton(onClick = onPick) { Text("Upload") }
        }
        Text("Images never leave your device.", style = MaterialTheme.typography.bodySmall)

        if (page == null) {
            Text("No pages yet. Take a photo or upload images to start.")
        } else {
            // Preview with buttons and pinch zoom
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(onClick = { s.zoomBy(-1) }) { Text("−") }
                        Text(
                            if (s.zoom == 1f) "Fit" else "${(s.zoom * 100).roundToInt()}%",
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                        OutlinedButton(onClick = { s.zoomBy(1) }) { Text("+") }
                        TextButton(onClick = { s.zoom = 1f }) { Text("Fit") }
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
                                .pointerInput(Unit) {
                                    detectTransformGestures { _, _, z, _ ->
                                        s.zoom = (s.zoom * z).coerceIn(0.5f, 4f)
                                    }
                                }
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center
                        ) {
                            preview?.let {
                                Image(
                                    bitmap = it.asImageBitmap(),
                                    contentDescription = "Page preview",
                                    contentScale = ContentScale.FillWidth,
                                    modifier = Modifier.width(fitW * s.zoom)
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { if (s.cur > 0) s.cur-- }) { Text("‹") }
                        Text(
                            "Page ${s.cur + 1} / ${s.pages.size}",
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center
                        )
                        TextButton(onClick = { if (s.cur < s.pages.lastIndex) s.cur++ }) { Text("›") }
                    }
                }
            }

            // Edit
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Edit page", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { s.update { it.copy(rot = (it.rot + 270) % 360) } }) { Text("Rotate L") }
                        OutlinedButton(onClick = { s.update { it.copy(rot = (it.rot + 90) % 360) } }) { Text("Rotate R") }
                        Button(onClick = onCrop) { Text("Crop") }
                        OutlinedButton(onClick = onDelete) { Text("Delete") }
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
                                onClick = { s.update { it.copy(filter = f) } },
                                label = { Text(label) }
                            )
                        }
                    }
                    Text("Brightness ${page.bright}")
                    Slider(
                        value = page.bright.toFloat(),
                        onValueChange = { v -> s.update { it.copy(bright = v.roundToInt()) } },
                        valueRange = 50f..150f
                    )
                    Text("Contrast ${page.contrast}")
                    Slider(
                        value = page.contrast.toFloat(),
                        onValueChange = { v -> s.update { it.copy(contrast = v.roundToInt()) } },
                        valueRange = 50f..200f
                    )
                }
            }

            // Export
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Export", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = s.name,
                        onValueChange = { s.name = it },
                        label = { Text("File name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = !s.opt.letter, onClick = { s.opt = s.opt.copy(letter = false) }, label = { Text("A4") })
                        FilterChip(selected = s.opt.letter, onClick = { s.opt = s.opt.copy(letter = true) }, label = { Text("Letter") })
                        FilterChip(selected = !s.opt.landscape, onClick = { s.opt = s.opt.copy(landscape = false) }, label = { Text("Portrait") })
                        FilterChip(selected = s.opt.landscape, onClick = { s.opt = s.opt.copy(landscape = true) }, label = { Text("Landscape") })
                    }
                    Text("Margin ${s.opt.marginMm.roundToInt()} mm")
                    Slider(
                        value = s.opt.marginMm,
                        onValueChange = { s.opt = s.opt.copy(marginMm = it) },
                        valueRange = 0f..30f
                    )
                    Text("Quality ${s.opt.quality}")
                    Slider(
                        value = s.opt.quality.toFloat(),
                        onValueChange = { s.opt = s.opt.copy(quality = it.roundToInt()) },
                        valueRange = 30f..100f
                    )
                    OutlinedTextField(
                        value = s.opt.watermark,
                        onValueChange = { s.opt = s.opt.copy(watermark = it) },
                        label = { Text("Watermark text") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = s.opt.header,
                        onValueChange = { s.opt = s.opt.copy(header = it) },
                        label = { Text("Header text") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = s.opt.password,
                        onValueChange = { s.opt = s.opt.copy(password = it) },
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
                        Checkbox(checked = s.opt.pageNumbers, onCheckedChange = { s.opt = s.opt.copy(pageNumbers = it) })
                        Text("Page numbers")
                        Spacer(Modifier.width(12.dp))
                        Checkbox(checked = s.opt.date, onCheckedChange = { s.opt = s.opt.copy(date = it) })
                        Text("Add date")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = onPdf, modifier = Modifier.weight(1f)) { Text("PDF") }
                        OutlinedButton(onClick = onSaveLib, modifier = Modifier.weight(1f)) { Text("Library") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { onImg(false, false) }, modifier = Modifier.weight(1f)) { Text("JPG") }
                        OutlinedButton(onClick = { onImg(false, true) }, modifier = Modifier.weight(1f)) { Text("PNG") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { onImg(true, false) }, modifier = Modifier.weight(1f)) { Text("All JPG") }
                        OutlinedButton(onClick = { onImg(true, true) }, modifier = Modifier.weight(1f)) { Text("All PNG") }
                    }
                    TextButton(onClick = onClear) { Text("Clear all pages") }
                }
            }
        }
    }
}
