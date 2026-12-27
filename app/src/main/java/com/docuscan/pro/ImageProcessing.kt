package com.docuscan.pro

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import android.graphics.PointF

enum class Filter { ORIG, ENH, E2, GRAY, BW }

data class EditPage(
    val source: Bitmap,
    val rot: Int = 0,
    val bright: Int = 100,
    val contrast: Int = 100,
    val filter: Filter = Filter.ENH,
    val warp: Bitmap? = null,          // perspective-corrected image (from crop)
    val quad: List<PointF>? = null     // crop corners in % (TL, TR, BR, BL)
)

// ---------- pixel helpers: RGB bytes, written like Uint8ClampedArray (round + clamp) ----------
private fun u(a: ByteArray, i: Int): Int = a[i].toInt() and 0xFF
private fun cl(v: Double): Byte = v.roundToInt().coerceIn(0, 255).toByte()
private fun lum(a: ByteArray, p: Int): Double =
    .299 * u(a, 3 * p) + .587 * u(a, 3 * p + 1) + .114 * u(a, 3 * p + 2)
private fun c01(x: Double) = x.coerceIn(0.0, 1.0)
private fun sb(e0: Double, e1: Double, x: Double): Double {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
    return t * t * (3 - 2 * t)
}

fun Bitmap.toRgb(): ByteArray {
    val n = width * height
    val ip = IntArray(n)
    getPixels(ip, 0, width, 0, 0, width, height)
    val o = ByteArray(n * 3)
    for (i in 0 until n) {
        val c = ip[i]
        o[3 * i] = (c shr 16).toByte()
        o[3 * i + 1] = (c shr 8).toByte()
        o[3 * i + 2] = c.toByte()
    }
    return o
}

fun ByteArray.toBitmap(w: Int, h: Int): Bitmap {
    val n = w * h
    val ip = IntArray(n)
    for (i in 0 until n) {
        ip[i] = (0xFF shl 24) or
                ((this[3 * i].toInt() and 0xFF) shl 16) or
                ((this[3 * i + 1].toInt() and 0xFF) shl 8) or
                (this[3 * i + 2].toInt() and 0xFF)
    }
    return Bitmap.createBitmap(ip, w, h, Bitmap.Config.ARGB_8888)
}

// ---------- render one page (rotate, brightness/contrast, filter) ----------
fun renderPage(p: EditPage, maxSide: Int): Bitmap {
    val im = p.warp ?: p.source
    val k = min(1f, maxSide.toFloat() / max(im.width, im.height))
    val w = max(1, (im.width * k).roundToInt())
    val h = max(1, (im.height * k).roundToInt())
    val odd = p.rot % 180 != 0
    val cw = if (odd) h else w
    val ch = if (odd) w else h

    val out = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.WHITE)
    canvas.save()
    canvas.translate(cw / 2f, ch / 2f)
    canvas.rotate(p.rot.toFloat())
    canvas.drawBitmap(
        im, null, RectF(-w / 2f, -h / 2f, w / 2f, h / 2f),
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    )
    canvas.restore()

    if (p.bright != 100 || p.contrast != 100 || p.filter != Filter.ORIG) {
        val px = out.toRgb()
        applyTone(px, cw, ch, p)
        val res = px.toBitmap(cw, ch)
        out.recycle()
        return res
    }
    return out
}

private fun applyTone(a: ByteArray, w: Int, h: Int, p: EditPage) {
    val bB = p.bright / 100.0
    val cC = p.contrast / 100.0
    val gray = p.filter == Filter.GRAY || p.filter == Filter.BW
    for (i in 0 until w * h) {
        val o = 3 * i
        var r = u(a, o).toDouble()
        var g = u(a, o + 1).toDouble()
        var b = u(a, o + 2).toDouble()
        if (gray) {
            val l = .299 * r + .587 * g + .114 * b
            r = l; g = l; b = l
        }
        a[o] = cl((r * bB - 128) * cC + 128)
        a[o + 1] = cl((g * bB - 128) * cC + 128)
        a[o + 2] = cl((b * bB - 128) * cC + 128)
    }
    when (p.filter) {
        Filter.BW -> bwClean(a, w, h)
        Filter.ENH -> enhColor(a, w, h)
        Filter.E2 -> enh2(a, w, h)
        else -> {}
    }
}

// ---------- sharpen (same kernel as the HTML version) ----------
private fun sharpen(a: ByteArray, w: Int, h: Int) {
    val c = a.copyOf()
    for (y in 1 until h - 1) for (x in 1 until w - 1) {
        val i = 3 * (y * w + x)
        for (k in 0..2) {
            val idx = i + k
            val v = u(c, idx)
            val nv = v + .7 * (4 * v - u(c, idx - 3) - u(c, idx + 3) - u(c, idx - w * 3) - u(c, idx + w * 3)) / 4
            a[idx] = cl(nv)
        }
    }
}

// ---------- paper colour per cell (bright percentile, spread, smoothed) ----------
private fun paperNorm(a: ByteArray, w: Int, h: Int): IntArray {
    val cs = max(8, (max(w, h) / 80.0).roundToInt())
    val gw = ceil(w.toDouble() / cs).toInt()
    val gh = ceil(h.toDouble() / cs).toInt()
    val G = Array(3) { FloatArray(gw * gh) }

    // 1) paper colour per cell = bright (about 85th percentile) value of each channel
    for (gy in 0 until gh) for (gx in 0 until gw) {
        val x0 = gx * cs; val y0 = gy * cs
        val x1 = min(w, x0 + cs); val y1 = min(h, y0 + cs)
        for (c in 0..2) {
            val hist = IntArray(256)
            var n = 0
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) { hist[u(a, 3 * (y * w + x) + c)]++; n++; x += 2 }
                y += 2
            }
            var acc = 0
            var v = 255
            val t = n * .15
            for (i in 255 downTo 0) { acc += hist[i]; if (acc >= t) { v = i; break } }
            G[c][gy * gw + gx] = v.toFloat()
        }
    }

    // 2) spread over neighbouring cells (max), then smooth
    fun sm(src: FloatArray): FloatArray {
        val t = FloatArray(gw * gh)
        val o = FloatArray(gw * gh)
        val r = 2
        for (y in 0 until gh) for (x in 0 until gw) {
            var m = 0f
            for (dy in -r..r) for (dx in -r..r) {
                val xx = (x + dx).coerceIn(0, gw - 1)
                val yy = (y + dy).coerceIn(0, gh - 1)
                val v = src[yy * gw + xx]
                if (v > m) m = v
            }
            t[y * gw + x] = m
        }
        for (y in 0 until gh) for (x in 0 until gw) {
            var s = 0f
            for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, gw - 1)
                val yy = (y + dy).coerceIn(0, gh - 1)
                s += t[yy * gw + xx]
            }
            o[y * gw + x] = s / 9f
        }
        return o
    }
    val B = Array(3) { sm(G[it]) }

    fun at(c: Int, fx0: Double, fy0: Double): Double {
        val fx = fx0.coerceIn(0.0, (gw - 1).toDouble())
        val fy = fy0.coerceIn(0.0, (gh - 1).toDouble())
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = min(gw - 1, x0 + 1); val y1 = min(gh - 1, y0 + 1)
        val tx = fx - x0; val ty = fy - y0
        val g = B[c]
        return (g[y0 * gw + x0] * (1 - tx) + g[y0 * gw + x1] * tx) * (1 - ty) +
                (g[y1 * gw + x0] * (1 - tx) + g[y1 * gw + x1] * tx) * ty
    }

    // 3) divide by paper colour -> paper white; collect a histogram for the black point
    val hs = IntArray(256)
    for (y in 0 until h) {
        val fy = (y + .5) / cs - .5
        for (x in 0 until w) {
            val fx = (x + .5) / cs - .5
            val i = 3 * (y * w + x)
            for (c in 0..2) {
                val bg = max(60.0, at(c, fx, fy))
                a[i + c] = cl(min(255.0, u(a, i + c) / bg * 255))
            }
            hs[lum(a, y * w + x).toInt()]++
        }
    }
    return hs
}

// ---------- Colour enhance (the "enh" filter) ----------
fun enhColor(a: ByteArray, w: Int, h: Int) {
    val n = w * h
    val hs = paperNorm(a, w, h)
    var cum = 0
    var lo = 0
    for (v in 0..255) { cum += hs[v]; if (cum >= n * .004) { lo = v; break } }
    lo = min(lo, 90)

    // 4) levels + darker text (gamma), richer colour, near-white paper forced to white
    for (p in 0 until n) {
        val o = 3 * p
        var r = max(0.0, (u(a, o) - lo) / (255.0 - lo))
        var g = max(0.0, (u(a, o + 1) - lo) / (255.0 - lo))
        var b = max(0.0, (u(a, o + 2) - lo) / (255.0 - lo))
        val L = .299 * r + .587 * g + .114 * b
        val C = max(r, max(g, b)) - min(r, min(g, b))
        val pm = sb(.70, .86, L) * (1 - sb(.10, .24, C))
        r = L + (r - L) * 1.35
        g = L + (g - L) * 1.35
        b = L + (b - L) * 1.35
        r = c01(r).pow(1.45)
        g = c01(g).pow(1.45)
        b = c01(b).pow(1.45)
        val m = min(r, min(g, b))
        val t = ((m - .80) / .12).coerceIn(0.0, 1.0)
        val k = t * t * (3 - 2 * t)
        val K = max(k, pm)
        a[o] = cl(255 * (r + (1 - r) * K))
        a[o + 1] = cl(255 * (g + (1 - g) * K))
        a[o + 2] = cl(255 * (b + (1 - b) * K))
    }
    sharpen(a, w, h)
}

// ---------- Soft enhance (the "e2" filter): keeps colour, removes shadows ----------
fun enh2(a: ByteArray, w: Int, h: Int) {
    val n = w * h
    val Y = DoubleArray(n) { lum(a, it) }
    val I = DoubleArray((w + 1) * (h + 1))
    for (y in 0 until h) {
        var r = 0.0
        for (x in 0 until w) {
            r += Y[y * w + x]
            I[(y + 1) * (w + 1) + x + 1] = I[y * (w + 1) + x + 1] + r
        }
    }
    val s = max(25, w shr 4)
    fun mean(x0: Int, y0: Int, x1: Int, y1: Int): Double =
        (I[y1 * (w + 1) + x1] - I[y0 * (w + 1) + x1] - I[y1 * (w + 1) + x0] + I[y0 * (w + 1) + x0]) /
                ((x1 - x0) * (y1 - y0)).toDouble()

    for (y in 0 until h) for (x in 0 until w) {
        val m = mean(max(0, x - s), max(0, y - s), min(w, x + s + 1), min(h, y + s + 1))
        val f = min(2.2, 255 / (m * .95 + 1))
        val o = 3 * (y * w + x)
        for (k in 0..2) {
            a[o + k] = cl(255 * (min(255.0, u(a, o + k) * f) / 255).pow(1.2))
        }
    }
    sharpen(a, w, h)
}

// ---------- Black & white: enhanced page turned into a clean grey with a contrast curve ----------
fun bwClean(a: ByteArray, w: Int, h: Int) {
    enhColor(a, w, h)
    val lo = .2
    val hi = .86
    for (p in 0 until w * h) {
        val o = 3 * p
        val g = (.299 * u(a, o) + .587 * u(a, o + 1) + .114 * u(a, o + 2)) / 255
        val t = ((g - lo) / (hi - lo)).coerceIn(0.0, 1.0)
        val v = 255 * t * t * (3 - 2 * t)
        a[o] = cl(v); a[o + 1] = cl(v); a[o + 2] = cl(v)
    }
}
