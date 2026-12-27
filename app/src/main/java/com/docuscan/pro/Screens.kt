package com.docuscan.pro

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun LibraryTab(
    lib: Library,
    version: Int,
    onOpen: (Doc) -> Unit,
    onPdf: (Doc) -> Unit,
    onFav: (Doc) -> Unit,
    onRename: (Doc, String) -> Unit,
    onDelete: (Doc) -> Unit
) {
    var q by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Doc?>(null) }
    var deleting by remember { mutableStateOf<Doc?>(null) }
    val docs = remember(version) { lib.list() }
    val shown = docs.filter { it.name.contains(q, ignoreCase = true) }

    Column(
        Modifier.fillMaxSize().padding(14.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = q,
            onValueChange = { q = it },
            label = { Text("Search documents") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (shown.isEmpty()) Text("No saved documents yet. Scan a document and tap Save to library.")

        shown.forEach { d ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Thumb(lib.pageFile(d, 0))
                    Text(
                        (if (d.fav) "★ " else "") + d.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${d.count} page(s) · ${DateFormat.getDateInstance().format(Date(d.date))}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { onOpen(d) }) { Text("Open") }
                        OutlinedButton(onClick = { onPdf(d) }) { Text("PDF") }
                        OutlinedButton(onClick = { onFav(d) }) { Text(if (d.fav) "Unfavorite" else "Favorite") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { renaming = d }) { Text("Rename") }
                        OutlinedButton(onClick = { deleting = d }) { Text("Delete") }
                    }
                }
            }
        }
    }

    renaming?.let { d ->
        var nn by remember(d) { mutableStateOf(d.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = nn, onValueChange = { nn = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    if (nn.isNotBlank()) onRename(d, nn.trim())
                    renaming = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } }
        )
    }

    deleting?.let { d ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \"${d.name}\"?") },
            text = { Text("This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    onDelete(d)
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun Thumb(file: File) {
    val bmp by produceState<Bitmap?>(initialValue = null, key1 = file.path) {
        value = withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 4 })
        }
    }
    bmp?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = ContentScale.Crop
        )
    }
}

@Composable
fun TextTab(
    text: String,
    onText: (String) -> Unit,
    lang: OcrLang,
    onLang: (OcrLang) -> Unit,
    onRead: (Boolean) -> Unit,
    onTxt: () -> Unit
) {
    val clip = LocalClipboardManager.current
    Column(
        Modifier.fillMaxSize().padding(14.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = lang == OcrLang.LATIN, onClick = { onLang(OcrLang.LATIN) }, label = { Text("English") })
            FilterChip(selected = lang == OcrLang.DEVANAGARI, onClick = { onLang(OcrLang.DEVANAGARI) }, label = { Text("Hindi") })
            FilterChip(selected = lang == OcrLang.GUJARATI, onClick = { onLang(OcrLang.GUJARATI) }, label = { Text("Gujarati") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onRead(false) }) { Text("Read current page") }
            OutlinedButton(onClick = { onRead(true) }) { Text("Read all") }
        }
        Text(
            "English aur Hindi Google ML Kit se, Gujarati Tesseract se device par padha jata hai. Internet ki zaroorat nahi.",
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            value = text,
            onValueChange = onText,
            label = { Text("Recognized text") },
            modifier = Modifier.fillMaxWidth().height(260.dp)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { clip.setText(AnnotatedString(text)) }) { Text("Copy") }
            OutlinedButton(onClick = onTxt) { Text("Download TXT") }
        }
    }
}
