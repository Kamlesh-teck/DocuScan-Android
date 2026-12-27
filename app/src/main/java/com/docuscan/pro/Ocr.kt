package com.docuscan.pro

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class OcrLang { LATIN, DEVANAGARI, GUJARATI }

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
}

// Model ko har baar assets se fresh copy karte hain, taaki purani ya adhuri file ki wajah se error na aaye
private fun tessRoot(ctx: Context): File {
    val root = File(ctx.filesDir, "tess")
    val td = File(root, "tessdata").apply { mkdirs() }
    val target = File(td, "guj.traineddata")
    ctx.assets.open("tessdata/guj.traineddata").use { input ->
        target.outputStream().use { input.copyTo(it) }
    }
    return root
}

private suspend fun recognizeGujarati(ctx: Context, bmp: Bitmap): String = withContext(Dispatchers.Default) {
    val root = tessRoot(ctx)
    val api = TessBaseAPI()
    try {
        if (!api.init(root.absolutePath, "guj")) {
            throw IllegalStateException("Gujarati model load nahi hua")
        }
        api.setImage(bmp)
        api.getUTF8Text() ?: ""
    } finally {
        api.recycle()
    }
}

// English aur Hindi: ML Kit (device par). Gujarati: Tesseract 5 (bundled model).
suspend fun recognizeText(ctx: Context, bmp: Bitmap, lang: OcrLang): String {
    if (lang == OcrLang.GUJARATI) return recognizeGujarati(ctx, bmp)

    val recognizer = when (lang) {
        OcrLang.LATIN -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        else -> TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
    }
    try {
        return recognizer.process(InputImage.fromBitmap(bmp, 0)).awaitResult().text
    } finally {
        recognizer.close()
    }
}
