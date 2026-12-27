package com.docuscan.pro

import android.graphics.Bitmap
import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.min

// Where the image is drawn inside the box (ContentScale.Fit, centred)
fun displayRect(cw: Float, ch: Float, iw: Int, ih: Int): Rect {
    val k = min(cw / iw, ch / ih)
    val w = iw * k
    val h = ih * k
    val l = (cw - w) / 2
    val t = (ch - h) / 2
    return Rect(l, t, l + w, t + h)
}

@Composable
fun CropScreen(
    source: Bitmap,
    quad: Quad,
    busy: String?,
    onQuad: (Quad) -> Unit,
    onAuto: () -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit
) {
    val latest by rememberUpdatedState(quad)
    val img = remember(source) { source.asImageBitmap() }

    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Corners ko page ke kinare par drag karo", style = MaterialTheme.typography.bodyMedium)
        busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth()) }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black)
                .pointerInput(source) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val r = displayRect(size.width.toFloat(), size.height.toFloat(), source.width, source.height)
                        var active = -1
                        var bestD = 80f
                        latest.forEachIndexed { i, p ->
                            val dx = r.left + p.x / 100f * r.width - down.position.x
                            val dy = r.top + p.y / 100f * r.height - down.position.y
                            val d = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                            if (d < bestD) { bestD = d; active = i }
                        }
                        if (active < 0) return@awaitEachGesture
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.first()
                            if (!ch.pressed) break
                            ch.consume()
                            val nx = ((ch.position.x - r.left) / r.width * 100f).coerceIn(0f, 100f)
                            val ny = ((ch.position.y - r.top) / r.height * 100f).coerceIn(0f, 100f)
                            onQuad(latest.toMutableList().also { it[active] = PointF(nx, ny) })
                        }
                    }
                }
        ) {
            Image(
                bitmap = img,
                contentDescription = "Page to crop",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit
            )
            Canvas(Modifier.fillMaxSize()) {
                val r = displayRect(size.width, size.height, source.width, source.height)
                val pts = quad.map { Offset(r.left + it.x / 100f * r.width, r.top + it.y / 100f * r.height) }
                val path = Path().apply {
                    moveTo(pts[0].x, pts[0].y)
                    lineTo(pts[1].x, pts[1].y)
                    lineTo(pts[2].x, pts[2].y)
                    lineTo(pts[3].x, pts[3].y)
                    close()
                }
                drawPath(path, Color(0x3312B5A6))
                drawPath(path, Color(0xFF12B5A6), style = Stroke(width = 4f))
                pts.forEach { p ->
                    drawCircle(color = Color(0xFF0B8F83), radius = 22f, center = p)
                    drawCircle(color = Color.White, radius = 22f, center = p, style = Stroke(width = 4f))
                }
            }
        }

        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAuto) { Text("Auto") }
            OutlinedButton(onClick = { onQuad(fullQuad()) }) { Text("Reset") }
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
            Button(onClick = onApply) { Text("Apply crop") }
        }
    }
}
