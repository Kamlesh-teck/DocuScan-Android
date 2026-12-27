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

// Tesseract ko model ki file folder ke roop mein chahiye: <root>/tessdata/guj.traineddata
private fun tessRoot(ctx: Context, lang: String): File {
    val root = File(ctx.filesDir, "tess")
    val td = File(root, "tessdata").apply { mkdirs() }
    val target = File(td, "$lang.traineddata")
    if (!target.exists() || target.length() == 0L) {
        ctx.assets.open("tessdata/$lang.traineddata").use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
    }
    return root
}

private suspend fun recognizeGujarati(ctx: Context, bmp: Bitmap): String = withContext(Dispatchers.Default) {
    val root = tessRoot(ctx, "guj")
    val api = TessBaseAPI()
    try {
        // tessdata_fast ki files sirf LSTM engine ke saath chalti hain, isliye LSTM mode zaroori hai
        if (!api.init(root.absolutePath, "guj", 1)) { // 1 = LSTM only engine
            throw IllegalStateException("Gujarati model load nahi hua")
        }
        api.setImage(bmp)
        api.getUTF8Text() ?: ""
    } finally {
        api.end()
    }
}

// English aur Hindi: ML Kit (device par). Gujarati: Tesseract (bundled model).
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
