package com.docuscan.pro

import android.graphics.Bitmap
import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

// ---------- auto crop: port of detectQuad ----------
fun detectQuad(src: Bitmap): Quad? {
    val k = 300f / max(src.width, src.height)
    val w = max(1, (src.width * k).roundToInt())
    val h = max(1, (src.height * k).roundToInt())
    val small = Bitmap.createScaledBitmap(src, w, h, true)
    val px = small.toRgb()
    val n = w * h

    val Y = IntArray(n) { (.299 * pu(px, 3 * it) + .587 * pu(px, 3 * it + 1) + .114 * pu(px, 3 * it + 2)).toInt() }

    // mask A: bright paper (Otsu threshold)
    val hist = DoubleArray(256)
    for (v in Y) hist[v]++
    var sum = 0.0
    for (v in 0..255) sum += v * hist[v]
    var wB = 0.0; var sB = 0.0; var best = -1.0; var th = 128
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
    val mA = ByteArray(n) { if (Y[it] > th) 1 else 0 }

    // mask B: colour far from the border colour
    val f = max(2, (min(w, h) * .03).roundToInt())
    val bs = ArrayList<Int>()
    for (j in 0 until h) for (i in 0 until w) if (i < f || j < f || i >= w - f || j >= h - f) bs.add(j * w + i)
    fun med(c: Int): Int { val v = bs.map { pu(px, 3 * it + c) }.sorted(); return v[v.size shr 1] }
    val bg0 = med(0); val bg1 = med(1); val bg2 = med(2)
    fun dist(p: Int): Int = abs(pu(px, 3 * p) - bg0) + abs(pu(px, 3 * p + 1) - bg1) + abs(pu(px, 3 * p + 2) - bg2)
    val bd = bs.map { dist(it) }.sorted()
    val tB = max(50.0, bd[(bd.size * .95).toInt()] * 1.5)
    val mB = ByteArray(n) { if (dist(it) > tB) 1 else 0 }

    val ra = analyseMask(mA, w, h)
    val rb = analyseMask(mB, w, h)
    val pick = if (ra != null && rb != null) (if (rb.second > ra.second) rb else ra) else (ra ?: rb)
    return pick?.first
}

private fun analyseMask(m0: ByteArray, w: Int, h: Int): Pair<Quad, Double>? {
    val n = w * h
    // close small gaps, fill text holes, then erode to cut thin bridges
    val mm = boxMorph(boxMorph(m0, w, h, 2, false), w, h, 2, true)

    // flood fill the background from the border; anything not reached is paper/object
    val out = BooleanArray(n)
    val st = ArrayDeque<Int>()
    fun push(o: Int) { if (mm[o].toInt() == 0 && !out[o]) { out[o] = true; st.addLast(o) } }
    for (i in 0 until w) { push(i); push((h - 1) * w + i) }
    for (j in 0 until h) { push(j * w); push(j * w + w - 1) }
    while (st.isNotEmpty()) {
        val o = st.removeLast()
        val i = o % w
        val j = o / w
        if (i > 0) push(o - 1)
        if (i < w - 1) push(o + 1)
        if (j > 0) push(o - w)
        if (j < h - 1) push(o + w)
    }
    val m = boxMorph(ByteArray(n) { if (out[it]) 0 else 1 }, w, h, 5, true)

    // largest connected component
    val seen = BooleanArray(n)
    var bestPts: ArrayList<Int>? = null
    for (s0 in 0 until n) {
        if (m[s0].toInt() == 0 || seen[s0]) continue
        val pts = ArrayList<Int>()
        val s = ArrayDeque<Int>()
        s.addLast(s0); seen[s0] = true
        while (s.isNotEmpty()) {
            val o = s.removeLast()
            pts.add(o)
            val i = o % w
            if (i > 0 && m[o - 1].toInt() == 1 && !seen[o - 1]) { seen[o - 1] = true; s.addLast(o - 1) }
            if (i < w - 1 && m[o + 1].toInt() == 1 && !seen[o + 1]) { seen[o + 1] = true; s.addLast(o + 1) }
            if (o >= w && m[o - w].toInt() == 1 && !seen[o - w]) { seen[o - w] = true; s.addLast(o - w) }
            if (o < n - w && m[o + w].toInt() == 1 && !seen[o + w]) { seen[o + w] = true; s.addLast(o + w) }
        }
        val cur = bestPts
        if (cur == null || pts.size > cur.size) bestPts = pts
    }
    val pts = bestPts ?: return null
    if (pts.size < n * .12 || pts.size > n * .97) return null

    // four extreme corners of the blob
    var tlX = 0; var tlY = 0; var tlS = Int.MAX_VALUE
    var brX = 0; var brY = 0; var brS = Int.MIN_VALUE
    var trX = 0; var trY = 0; var trD = Int.MIN_VALUE
    var blX = 0; var blY = 0; var blD = Int.MAX_VALUE
    var cx = 0.0; var cy = 0.0
    for (o in pts) {
        val i = o % w
        val j = o / w
        val s = i + j
        val d = i - j
        cx += i; cy += j
        if (s < tlS) { tlS = s; tlX = i; tlY = j }
        if (s > brS) { brS = s; brX = i; brY = j }
        if (d > trD) { trD = d; trX = i; trY = j }
        if (d < blD) { blD = d; blX = i; blY = j }
    }
    cx /= pts.size; cy /= pts.size

    // push each corner slightly outward so the crop keeps the page edge
    val grow = 6.0
    fun outward(x: Int, y: Int): PointF {
        val dx = x - cx
        val dy = y - cy
        val l = hypot(dx, dy).let { if (it == 0.0) 1.0 else it }
        return PointF(
            (x + dx / l * grow).coerceIn(0.0, (w - 1).toDouble()).toFloat(),
            (y + dy / l * grow).coerceIn(0.0, (h - 1).toDouble()).toFloat()
        )
    }
    val ql = listOf(
        outward(tlX, tlY), outward(trX, trY), outward(brX, brY), outward(blX, blY)
    )

    var ar = 0.0
    for (i in 0 until 4) {
        val p = ql[i]
        val r = ql[(i + 1) % 4]
        ar += (p.x * r.y - r.x * p.y).toDouble()
    }
    ar = abs(ar) / 2
    if (ar < n * .1) return null

    val fill = min(1.0, pts.size / ar)
    val score = fill * (.6 + .4 * min(1.0, ar / (n * .6)))
    return Pair(ql.map { PointF(it.x / w * 100f, it.y / h * 100f) }, score)
}

private fun boxMorph(m: ByteArray, w: Int, h: Int, r: Int, erode: Boolean): ByteArray {
    val t = ByteArray(w * h)
    val o = ByteArray(w * h)
    for (j in 0 until h) for (i in 0 until w) {
        var v = if (erode) 1 else 0
        for (d in -r..r) {
            val x = i + d
            val p = if (x < 0 || x >= w) 0 else m[j * w + x].toInt()
            if (erode) { if (p == 0) { v = 0; break } } else if (p == 1) { v = 1; break }
        }
        t[j * w + i] = v.toByte()
    }
    for (j in 0 until h) for (i in 0 until w) {
        var v = if (erode) 1 else 0
        for (d in -r..r) {
            val y = j + d
            val p = if (y < 0 || y >= h) 0 else t[y * w + i].toInt()
            if (erode) { if (p == 0) { v = 0; break } } else if (p == 1) { v = 1; break }
        }
        o[j * w + i] = v.toByte()
    }
    return o
}

// ---------- perspective warp: port of warpQuad (bilinear) ----------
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
