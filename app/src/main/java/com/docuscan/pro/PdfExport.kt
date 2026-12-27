package com.docuscan.pro

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import java.io.ByteArrayOutputStream
import java.util.Date
import kotlin.math.max
import kotlin.math.min

data class PdfOptions(
    val landscape: Boolean = false,
    val letter: Boolean = false,
    val marginMm: Float = 8f,
    val quality: Int = 80,
    val watermark: String = "",
    val header: String = "",
    val pageNumbers: Boolean = false,
    val date: Boolean = false,
    val password: String = ""
)

private const val PT_PER_MM = 72f / 25.4f

fun jpegBytes(b: Bitmap, quality: Int): ByteArray =
    ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

fun buildPdf(pages: List<Bitmap>, o: PdfOptions): ByteArray {
    val base = if (o.letter) PDRectangle.LETTER else PDRectangle.A4
    val W = if (o.landscape) base.height else base.width
    val H = if (o.landscape) base.width else base.height
    val m = o.marginMm * PT_PER_MM
    val font = PDType1Font.HELVETICA
    val doc = PDDocument()

    val dateText = if (o.date) java.text.DateFormat.getDateInstance().format(Date()) else ""
    val head = listOf(o.header, dateText).filter { it.isNotBlank() }.joinToString("   ")
    val topY = H - max(5f, o.marginMm / 2) * PT_PER_MM
    val bottomY = max(3f, o.marginMm / 3) * PT_PER_MM

    pages.forEachIndexed { i, bmp ->
        val page = PDPage(PDRectangle(W, H))
        doc.addPage(page)
        val img = JPEGFactory.createFromByteArray(doc, jpegBytes(bmp, o.quality))
        val r = min((W - 2 * m) / bmp.width, (H - 2 * m) / bmp.height)
        val w = bmp.width * r
        val h = bmp.height * r

        val cs = PDPageContentStream(doc, page)
        cs.drawImage(img, (W - w) / 2, (H - h) / 2, w, h)

        if (o.watermark.isNotBlank()) {
            // jsPDF used 18% opacity; here a light grey stands in for it
            val size = 54f
            val tw = font.getStringWidth(o.watermark) / 1000f * size
            cs.beginText()
            cs.setFont(font, size)
            cs.setNonStrokingColor(0.85f)
            cs.newLineAtOffset(W / 2 - tw / 2, H / 2)
            cs.showText(o.watermark)
            cs.endText()
        }
        if (head.isNotEmpty()) {
            cs.beginText()
            cs.setFont(font, 9f)
            cs.setNonStrokingColor(0.24f)
            cs.newLineAtOffset(m, topY)
            cs.showText(head)
            cs.endText()
        }
        if (o.pageNumbers) {
            val t = "${i + 1} / ${pages.size}"
            val tw = font.getStringWidth(t) / 1000f * 9f
            cs.beginText()
            cs.setFont(font, 9f)
            cs.setNonStrokingColor(0.24f)
            cs.newLineAtOffset(W / 2 - tw / 2, bottomY)
            cs.showText(t)
            cs.endText()
        }
        cs.close()
    }

    if (o.password.isNotEmpty()) {
        val ap = AccessPermission()
        ap.setCanPrint(true)
        ap.setCanPrintDegraded(true)
        ap.setCanModify(false)
        ap.setCanExtractContent(false)
        ap.setCanModifyAnnotations(false)
        ap.setCanFillInForm(false)
        ap.setCanExtractForAccessibility(false)
        ap.setCanAssembleDocument(false)
        doc.protect(StandardProtectionPolicy(o.password, o.password, ap))
    }

    val out = ByteArrayOutputStream()
    doc.save(out)
    doc.close()
    return out.toByteArray()
}

// Saves to Downloads/DocuScan (no storage permission needed on Android 10+)
fun saveToDownloads(ctx: Context, name: String, mime: String, bytes: ByteArray): Uri? {
    val resolver = ctx.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, mime)
        put(MediaStore.Downloads.RELATIVE_PATH, "Download/DocuScan")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
    resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return null
    values.clear()
    values.put(MediaStore.Downloads.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
    return uri
}
