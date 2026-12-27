package com.docuscan.pro

import android.graphics.Bitmap
import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Crop corners TL, TR, BR, BL in PERCENT of image size
typealias Quad = List<PointF>

fun fullQuad(): Quad = listOf(PointF(0f, 0f), PointF(100f, 0f), PointF(100f, 100f), PointF(0f, 100f))
fun defaultQuad(): Quad = listOf(PointF(3f, 3f), PointF(97f, 3f), PointF(97f, 97f), PointF(3f, 97f))

fun isFullQuad(q: Quad): Boolean {
    val t = fullQuad()
    return q.indices.all { abs(q[it].x - t[it].x) < .5f && abs(q[it].y - t[it].y) < .5f }
}

private fun pu(a: ByteArray, i: Int): Int = a[i].toInt() and 0xFF
private fun pc(v: Double): Byte = v.roundToInt().coerceIn(0, 255).toByte()

// Otsu: best brightness threshold between paper and background
private fun otsu(y: IntArray): Int {
    val hist = DoubleArray(256)
    for (v in y) hist[v]++
    val n = y.size.toDouble()
    var sum = 0.0
    for (v in 0..255) sum += v * hist[v]
    var wB = 0.0
    var sB = 0.0
    var best = -1.0
    var th = 128
    for (v in 0..255) {
        wB += hist[v]
        if (wB == 0.0) continue
        val wF = n - wB
        if (wF == 0.0) break
        sB += v * hist[v]
        val d = sB / wB - (sum - sB) / wF
        val s = wB * wF * d * d
        if (s > best) { best = s; th = v }
    }
    return th
}

// ---------- auto crop ----------
// 1) dark pixels connected to the border = background
// 2) the largest remaining blob = paper (text holes inside paper stay paper)
// 3) smallest tilted rectangle around that blob = page corners
fun detectQuad(src: Bitmap): Quad? {
    val k = 320f / max(src.width, src.height)
    val w = max(2, (src.width * k).roundToInt())
    val h = max(2, (src.height * k).roundToInt())
    val small = Bitmap.createScaledBitmap(src, w, h, true)
    val px = small.toRgb()
    val n = w * h

    val Y = IntArray(n) { (.299 * pu(px, 3 * it) + .587 * pu(px, 3 * it + 1) + .114 * pu(px, 3 * it + 2)).toInt() }
    val th = otsu(Y)

    // 1) flood the dark background from the border
    val bg = BooleanArray(n)
    val stack = IntArray(n)
    var sp = 0
    fun seed(o: Int) {
        if (!bg[o] && Y[o] <= th) {
            bg[o] = true
            stack[sp++] = o
        }
    }
    for (i in 0 until w) { seed(i); seed((h - 1) * w + i) }
    for (j in 0 until h) { seed(j * w); seed(j * w + w - 1) }
    while (sp > 0) {
        val o = stack[--sp]
        val i = o % w
        val j = o / w
        if (i > 0) seed(o - 1)
        if (i < w - 1) seed(o + 1)
        if (j > 0) seed(o - w)
        if (j < h - 1) seed(o + w)
    }

    // 2) largest paper blob
    val seen = BooleanArray(n)
    val q = IntArray(n)
    var bestPts = IntArray(0)
    for (s0 in 0 until n) {
        if (bg[s0] || seen[s0]) continue
        var head = 0
        var tail = 0
        q[tail++] = s0
        seen[s0] = true
        while (head < tail) {
            val o = q[head++]
            val i = o % w
            val j = o / w
            if (i > 0 && !bg[o - 1] && !seen[o - 1]) { seen[o - 1] = true; q[tail++] = o - 1 }
            if (i < w - 1 && !bg[o + 1] && !seen[o + 1]) { seen[o + 1] = true; q[tail++] = o + 1 }
            if (j > 0 && !bg[o - w] && !seen[o - w]) { seen[o - w] = true; q[tail++] = o - w }
            if (j < h - 1 && !bg[o + w] && !seen[o + w]) { seen[o + w] = true; q[tail++] = o + w }
        }
        if (tail > bestPts.size) bestPts = q.copyOf(tail)
    }
    val cnt = bestPts.size
    if (cnt < n * 0.08 || cnt > n * 0.98) return null

    // 3) smallest-area tilted rectangle around the blob (try every degree)
    val xs = FloatArray(cnt) { (bestPts[it] % w).toFloat() }
    val ys = FloatArray(cnt) { (bestPts[it] / w).toFloat() }
    var bestArea = Double.MAX_VALUE
    var bestC: List<Pair<Double, Double>> = emptyList()
    for (deg in 0 until 90) {
        val a = Math.toRadians(deg.toDouble())
        val c = cos(a)
        val s = sin(a)
        var minU = Double.MAX_VALUE
        var maxU = -Double.MAX_VALUE
        var minV = Double.MAX_VALUE
        var maxV = -Double.MAX_VALUE
        for (t in 0 until cnt) {
            val u = xs[t] * c + ys[t] * s
            val v = -xs[t] * s + ys[t] * c
            if (u < minU) { minU = u }
            if (u > maxU) { maxU = u }
            if (v < minV) { minV = v }
            if (v > maxV) { maxV = v }
        }
        val area = (maxU - minU) * (maxV - minV)
        if (area < bestArea) {
            bestArea = area
            bestC = listOf(minU to minV, maxU to minV, maxU to maxV, minU to maxV)
                .map { (u, v) -> (u * c - v * s) to (u * s + v * c) }
        }
    }
    if (bestArea < n * 0.08 || bestArea > n * 0.97) return null

    // order the corners TL, TR, BR, BL
    val mx = bestC.sumOf { it.first } / 4.0
    val my = bestC.sumOf { it.second } / 4.0
    val byAngle = bestC.sortedBy { atan2(it.second - my, it.first - mx) }
    val start = byAngle.indices.minByOrNull { byAngle[it].first + byAngle[it].second }!!
    val ordered = (0 until 4).map { byAngle[(start + it) % 4] }
    return ordered.map {
        PointF(
            (it.first / w * 100).toFloat().coerceIn(0f, 100f),
            (it.second / h * 100).toFloat().coerceIn(0f, 100f)
        )
    }
}

// ---------- perspective warp (bilinear) ----------
fun warpQuad(src: Bitmap, q: Quad): Bitmap {
    val W = src.width
    val H = src.height
    val P = q.map { PointF(it.x * W / 100f, it.y * H / 100f) }
    fun d(a: PointF, b: PointF): Double = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())
    var w = max(d(P[0], P[1]), d(P[3], P[2])).roundToInt()
    var h = max(d(P[0], P[3]), d(P[1], P[2])).roundToInt()
    val k = min(1.0, 3000.0 / max(w, h))
    w = max(2, (w * k).roundToInt())
    h = max(2, (h * k).roundToInt())

    val S = src.toRgb()
    val D = ByteArray(w * h * 3)
    for (y in 0 until h) {
        val v = y.toDouble() / (h - 1)
        val lx = P[0].x + (P[3].x - P[0].x) * v
        val ly = P[0].y + (P[3].y - P[0].y) * v
        val rx = P[1].x + (P[2].x - P[1].x) * v
        val ry = P[1].y + (P[2].y - P[1].y) * v
        for (x in 0 until w) {
            val u = x.toDouble() / (w - 1)
            val px = lx + (rx - lx) * u
            val py = ly + (ry - ly) * u
            val x0 = floor(px).toInt().coerceIn(0, W - 2)
            val y0 = floor(py).toInt().coerceIn(0, H - 2)
            val fx = (px - x0).coerceIn(0.0, 1.0)
            val fy = (py - y0).coerceIn(0.0, 1.0)
            val i = (y0 * W + x0) * 3
            val i2 = i + W * 3
            val o = (y * w + x) * 3
            for (c in 0..2) {
                val top = pu(S, i + c) * (1 - fx) + pu(S, i + 3 + c) * fx
                val bot = pu(S, i2 + c) * (1 - fx) + pu(S, i2 + 3 + c) * fx
                D[o + c] = pc(top * (1 - fy) + bot * fy)
            }
        }
    }
    return D.toBitmap(w, h)
}
