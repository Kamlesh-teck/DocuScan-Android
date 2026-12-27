package com.docuscan.pro

import android.graphics.Bitmap
import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

// Image ko box ke andar fit karke center mein rakhta hai
fun displayRect(cw: Float, ch: Float, iw: Int, ih: Int): Rect {
    val k = min(cw / iw, ch / ih)
    val w = iw * k
    val h = ih * k
    val l = (cw - w) / 2
    val t = (ch - h) / 2
    return Rect(l, t, l + w, t + h)
}

// Index 0-3: corners (TL, TR, BR, BL). Index 4-7: edge handles (top, right, bottom, left).
private fun handlePositions(q: Quad, r: Rect): List<Offset> {
    val corners = q.map { Offset(r.left + it.x / 100f * r.width, r.top + it.y / 100f * r.height) }
    val mids = (0..3).map { i -> (corners[i] + corners[(i + 1) % 4]) / 2f }
    return corners + mids
}

// Corner: sirf wahi kona move hota hai.
// Edge: line sirf apne perpendicular direction mein move hoti hai, bagal mein nahi.
private fun movedQuad(start: Quad, idx: Int, delta: Offset, r: Rect): Quad {
    val out = start.map { PointF(it.x, it.y) }.toMutableList()
    fun clampPt(x: Float, y: Float) = PointF(x.coerceIn(0f, 100f), y.coerceIn(0f, 100f))
    if (idx < 4) {
        val p = start[idx]
        out[idx] = clampPt(p.x + delta.x / r.width * 100f, p.y + delta.y / r.height * 100f)
    } else {
        val e = idx - 4
        val a = start[e]
        val b = start[(e + 1) % 4]
        val ax = a.x / 100f * r.width
        val ay = a.y / 100f * r.height
        val bx = b.x / 100f * r.width
        val by = b.y / 100f * r.height
        val ex = bx - ax
        val ey = by - ay
        val len = hypot(ex.toDouble(), ey.toDouble()).toFloat()
        if (len < 1f) return out
        val nx = -ey / len
        val ny = ex / len
        val d = delta.x * nx + delta.y * ny
        val mx = nx * d / r.width * 100f
        val my = ny * d / r.height * 100f
        out[e] = clampPt(a.x + mx, a.y + my)
        out[(e + 1) % 4] = clampPt(b.x + mx, b.y + my)
    }
    return out
}

// Zoom window: chhota magnifier jo drag ke waqt dikhta hai
@Composable
private fun Loupe(source: Bitmap, img: ImageBitmap, pct: Offset, quad: Quad, scale: Float) {
    Box(
        Modifier
            .size(130.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(3.dp, Color.White, RoundedCornerShape(16.dp))
            .background(Color.Black)
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val W = size.width
            val minSide = min(source.width, source.height)
            val cx = pct.x / 100f * source.width
            val cy = pct.y / 100f * source.height
            val region = (W / (3f * scale)).coerceIn(20f, minSide.toFloat())
            val s = region.roundToInt().coerceIn(1, minSide)
            val ox = (cx - s / 2f).roundToInt().coerceIn(0, source.width - s)
            val oy = (cy - s / 2f).roundToInt().coerceIn(0, source.height - s)
            drawImage(
                img,
                srcOffset = IntOffset(ox, oy),
                srcSize = IntSize(s, s),
                dstSize = IntSize(W.roundToInt(), W.roundToInt())
            )
            val path = Path()
            quad.forEachIndexed { i, p ->
                val X = (p.x / 100f * source.width - ox) / s * W
                val Y = (p.y / 100f * source.height - oy) / s * W
                if (i == 0) path.moveTo(X, Y) else path.lineTo(X, Y)
            }
            path.close()
            drawPath(path, Color(0xFF12B5A6), style = Stroke(width = 3f))
            val m = W / 2f
            drawLine(Color.White, Offset(m - 18f, m), Offset(m + 18f, m), strokeWidth = 2f)
            drawLine(Color.White, Offset(m, m - 18f), Offset(m, m + 18f), strokeWidth = 2f)
            drawCircle(Color(0xFFE11D48), radius = 5f, center = Offset(m, m), style = Stroke(width = 2f))
        }
    }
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
    var dragging by remember { mutableIntStateOf(-1) }
    var loupePct by remember { mutableStateOf<Offset?>(null) }
    var loupeScale by remember { mutableFloatStateOf(1f) }

    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Kone ya line ke beech ka handle drag karo", style = MaterialTheme.typography.bodyMedium)
        busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth()) }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black)
                .pointerInput(source) {
                    val hitR = 40.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val r = displayRect(size.width.toFloat(), size.height.toFloat(), source.width, source.height)
                        val startQ = latest
                        val handles = handlePositions(startQ, r)

                        var active = -1
                        var bestD = hitR
                        handles.forEachIndexed { i, o ->
                            val d = (o - down.position).getDistance()
                            if (d < bestD) {
                                bestD = d
                                active = i
                            }
                        }
                        if (active < 0) return@awaitEachGesture

                        dragging = active
                        loupeScale = r.width / source.width
                        val start = down.position

                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.first()
                            if (!ch.pressed) break
                            ch.consume()
                            val nq = movedQuad(startQ, active, ch.position - start, r)
                            onQuad(nq)
                            val p = if (active < 4) {
                                nq[active]
                            } else {
                                val e = active - 4
                                PointF((nq[e].x + nq[(e + 1) % 4].x) / 2f, (nq[e].y + nq[(e + 1) % 4].y) / 2f)
                            }
                            loupePct = Offset(p.x, p.y)
                        }
                        dragging = -1
                        loupePct = null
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
                val hs = handlePositions(quad, r)
                val path = Path()
                hs.take(4).forEachIndexed { i, o -> if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
                path.close()
                drawPath(path, Color(0x3312B5A6))
                drawPath(path, Color(0xFF12B5A6), style = Stroke(width = 4f))
                hs.forEachIndexed { i, o ->
                    val rad = if (i < 4) 14.dp.toPx() else 9.dp.toPx()
                    drawCircle(Color(0xFF0B8F83), radius = rad, center = o)
                    drawCircle(Color.White, radius = rad, center = o, style = Stroke(width = 3.dp.toPx()))
                }
            }
            val lp = loupePct
            if (dragging >= 0 && lp != null) {
                Box(
                    Modifier.fillMaxSize().padding(8.dp),
                    contentAlignment = if (lp.x < 50f) Alignment.TopEnd else Alignment.TopStart
                ) {
                    Loupe(source, img, lp, latest, loupeScale)
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onAuto, modifier = Modifier.weight(1f)) { Text("Auto") }
            OutlinedButton(onClick = { onQuad(defaultQuad()) }, modifier = Modifier.weight(1f)) { Text("Reset") }
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("Cancel") }
            Button(onClick = onApply, modifier = Modifier.weight(1.2f)) { Text("Apply") }
        }
        }
    }
}
